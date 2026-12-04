package bzn.testkit.dst;

import bzn.testkit.dst.Dst.Outcome;
import java.util.ArrayList;
import java.util.List;

/**
 * Ví dụ "bộ đếm có chủ" cho khung DST (việc P0-05): một trong ba node giữ lease trong DB và là nơi duy nhất được tăng
 * bộ đếm. Client gửi lệnh tăng tới node bất kỳ.
 * <ul>
 *   <li>{@link Variant#FENCED}: mỗi lần ghi kiểm {@code lease.epoch == myEpoch} trong cùng transaction
 *       (quyền ghi kiểm tại nơi commit, ADR-0004) và đọc giá trị trong DB.</li>
 *   <li>{@link Variant#LEASE_ONLY}: lỗi cài cố ý. Node tin lease trong bộ nhớ, giữ giá trị trong bộ nhớ và ghi đè
 *       mù giá trị đó vào DB. Lệnh ghi chậm của chủ cũ tới sau khi chủ mới đã tăng, hoặc hai lệnh của cùng một chủ
 *       tới DB đảo thứ tự, đều làm mất các lần tăng đã báo thành công.</li>
 * </ul>
 * Bất biến: số lần tăng đã báo thành công ≤ giá trị trong DB ≤ số lần tăng đã gửi.
 */
final class OwnedCounterScenario implements Dst.Scenario<OwnedCounterScenario.Config> {

    enum Variant { FENCED, LEASE_ONLY }

    record Config(Variant variant, int nodes, long durationMs, long requestEveryMs, boolean crashes,
                  SimNetwork.Config network) {

        static Config defaults(Variant v) {
            // Không lặp gói ở ví dụ này: lặp gói cần chống trùng theo mã lệnh, là chủ đề của phép thử khác.
            return new Config(v, 3, 10_000, 15, true, new SimNetwork.Config(1, 20, 0.01, 0.02, 200, 2_500, 0));
        }

        /** Các cấu hình nhỏ hơn để thu nhỏ kịch bản lỗi. */
        List<Config> smaller() {
            List<Config> out = new ArrayList<>();
            if (durationMs > 1_000) {
                out.add(new Config(variant, nodes, durationMs / 2, requestEveryMs, crashes, network));
            }
            if (crashes) {
                out.add(new Config(variant, nodes, durationMs, requestEveryMs, false, network));
            }
            if (nodes > 2) {
                out.add(new Config(variant, nodes - 1, durationMs, requestEveryMs, crashes, network));
            }
            if (network.dropRate() > 0 || network.duplicateRate() > 0) {
                out.add(new Config(variant, nodes, durationMs, requestEveryMs, crashes,
                        new SimNetwork.Config(network.minLatencyMs(), network.maxLatencyMs(), 0, network.slowRate(),
                                network.slowMinMs(), network.slowMaxMs(), 0)));
            }
            return out;
        }
    }

    static final long LEASE_MS = 1_000;
    static final long SAFETY_MS = 100;
    static final long DB_TIMEOUT_MS = 3_000;

    record Lease(String owner, long epoch, long expiresAt) {
    }

    record Counter(long value) {
    }

    record Increment(long reqId) {
    }

    record Reply(long reqId, String status) {
    }

    private record LeaseResult(String status, long epoch) {
    }

    static final long START_MILLIS = 1_764_806_400_000L;

    @Override
    public Outcome run(long seed, Config config) {
        Simulation sim = new Simulation(seed, START_MILLIS);
        SimNetwork net = new SimNetwork(sim, config.network());
        SimDb db = new SimDb(sim, net, "db");
        db.setProcessingDelay(0, 2);
        db.start();
        List<CounterNode> nodes = new ArrayList<>();
        for (int i = 1; i <= config.nodes(); i++) {
            CounterNode n = new CounterNode(sim, net, "n" + i, config.variant());
            nodes.add(n);
            n.start();
        }
        Client client = new Client(sim, net, nodes, config);
        client.start();
        if (config.crashes()) {
            scheduleCrashes(sim, nodes, config.durationMs());
        }
        InvariantViolation violation = null;
        try {
            sim.runFor(config.durationMs() + 2 * DB_TIMEOUT_MS, () -> check(db, client));
            long value = db.peek("counter", Counter.class).map(Counter::value).orElse(0L);
            if (value > client.sent) {
                throw new InvariantViolation("counter " + value + " > increments sent " + client.sent);
            }
        } catch (InvariantViolation v) {
            violation = v;
        }
        return Outcome.of(sim, violation);
    }

    private static void check(SimDb db, Client client) {
        long value = db.peek("counter", Counter.class).map(Counter::value).orElse(0L);
        if (value < client.acked) {
            throw new InvariantViolation("lost increments: counter " + value + " < acknowledged " + client.acked);
        }
    }

    private static void scheduleCrashes(Simulation sim, List<CounterNode> nodes, long durationMs) {
        for (long t = sim.between(500, 3_000); t < durationMs; t += sim.between(1_000, 4_000)) {
            CounterNode victim = nodes.get(sim.random().nextInt(nodes.size()));
            long down = sim.between(200, 2_000);
            sim.schedule(t, "crash " + victim.id(), victim::crash);
            sim.schedule(t + down, "restart " + victim.id(), () -> {
                if (!victim.isUp()) {
                    victim.start();
                }
            });
        }
    }

    /** Node có thể giữ lease và tăng bộ đếm. */
    static final class CounterNode extends SimNode {
        private final Variant variant;
        private final SimClock clock;
        private long epoch;
        private long leaseUntil;
        private Long cached;

        CounterNode(Simulation sim, SimNetwork net, String id, Variant variant) {
            super(sim, net, id);
            this.variant = variant;
            this.clock = sim.clock(0);
        }

        @Override
        protected void onStart() {
            tick();
        }

        @Override
        protected void onCrash() {
            epoch = 0;
            leaseUntil = 0;
            cached = null;
        }

        private boolean owner() {
            return clock.millis() < leaseUntil;
        }

        private void tick() {
            long sentAt = clock.millis();
            String me = id;
            db("db").<LeaseResult>call("lease", tx -> {
                Lease l = tx.get("lease", Lease.class).orElse(new Lease(null, 0, 0));
                if (me.equals(l.owner())) {
                    tx.put("lease", new Lease(me, l.epoch(), tx.now() + LEASE_MS));
                    return new LeaseResult("held", l.epoch());
                }
                if (l.expiresAt() <= tx.now()) {
                    tx.put("lease", new Lease(me, l.epoch() + 1, tx.now() + LEASE_MS));
                    return new LeaseResult("acquired", l.epoch() + 1);
                }
                return new LeaseResult("other", l.epoch());
            }, DB_TIMEOUT_MS, r -> {
                if (r instanceof DbResult.Ok<LeaseResult> ok && !ok.value().status().equals("other")) {
                    if (ok.value().epoch() != epoch) {
                        cached = null; // đổi thế hệ: phải nạp lại
                    }
                    epoch = ok.value().epoch();
                    leaseUntil = sentAt + LEASE_MS - SAFETY_MS;
                    if (variant == Variant.LEASE_ONLY && cached == null) {
                        load();
                    }
                }
            });
            after(sim.between(150, 250), "tick", this::tick);
        }

        private void load() {
            db("db").<Long>call("load", tx -> tx.get("counter", Counter.class).map(Counter::value).orElse(0L),
                    DB_TIMEOUT_MS, r -> {
                        if (r instanceof DbResult.Ok<Long> ok && cached == null) {
                            cached = ok.value();
                        }
                    });
        }

        @Override
        protected void onMessage(Message m) {
            if (!(m.payload() instanceof Increment inc)) {
                return;
            }
            if (!owner() || (variant == Variant.LEASE_ONLY && cached == null)) {
                send(m.from(), new Reply(inc.reqId(), "not-owner"));
                return;
            }
            long myEpoch = epoch;
            SimDb.Work<Long> work;
            if (variant == Variant.FENCED) {
                work = tx -> {
                    Lease l = tx.get("lease", Lease.class).orElseThrow(() -> new TxAbort("no lease"));
                    if (l.epoch() != myEpoch) {
                        throw new TxAbort("fenced: epoch " + l.epoch() + " != " + myEpoch);
                    }
                    long next = tx.get("counter", Counter.class).map(Counter::value).orElse(0L) + 1;
                    tx.put("counter", new Counter(next));
                    return next;
                };
            } else {
                long next = ++cached;
                work = tx -> {
                    tx.put("counter", new Counter(next));
                    return next;
                };
            }
            db("db").call("inc " + inc.reqId(), work, DB_TIMEOUT_MS, r -> send(m.from(), new Reply(inc.reqId(),
                    switch (r) {
                        case DbResult.Ok<Long> ok -> "ok";
                        case DbResult.Aborted<Long> a -> "rejected";
                        case DbResult.Timeout<Long> t -> "unknown";
                    })));
        }
    }

    /** Gửi lệnh tăng đều đặn tới node ngẫu nhiên; đếm số đã gửi và số đã báo thành công. */
    static final class Client extends SimNode {
        private final List<CounterNode> nodes;
        private final Config config;
        long sent;
        long acked;
        private long nextReq;

        Client(Simulation sim, SimNetwork net, List<CounterNode> nodes, Config config) {
            super(sim, net, "client");
            this.nodes = nodes;
            this.config = config;
        }

        @Override
        protected void onStart() {
            loop();
        }

        private void loop() {
            if (sim.now() - START_MILLIS >= config.durationMs()) {
                return;
            }
            CounterNode target = nodes.get(sim.random().nextInt(nodes.size()));
            sent++;
            send(target.id(), new Increment(nextReq++));
            after(sim.between(1, 2 * config.requestEveryMs()), "next", this::loop);
        }

        @Override
        protected void onMessage(Message m) {
            if (m.payload() instanceof Reply r && r.status().equals("ok")) {
                acked++;
            }
        }
    }
}
