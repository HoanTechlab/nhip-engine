package bzn.cluster.dst;

import bzn.cluster.dst.Messages.AdvanceMsg;
import bzn.cluster.dst.Messages.BetReplyMsg;
import bzn.cluster.dst.Messages.CancelReq;
import bzn.cluster.dst.Messages.CancelResp;
import bzn.cluster.dst.Messages.HoldReq;
import bzn.cluster.dst.Messages.HoldResp;
import bzn.cluster.dst.Messages.PlaceBetMsg;
import bzn.cluster.dst.Messages.ReplyTo;
import bzn.cluster.dst.Messages.RoundReplyMsg;
import bzn.cluster.node.HostHandle;
import bzn.cluster.node.NodeAgent;
import bzn.cluster.room.AppendOutcome;
import bzn.cluster.room.BetIntent;
import bzn.cluster.room.ExcludeDecision;
import bzn.cluster.room.HoldOutcome;
import bzn.cluster.room.JournalRecord;
import bzn.cluster.room.Journaled;
import bzn.cluster.room.Recovery;
import bzn.cluster.room.RoomHost;
import bzn.cluster.room.RoomHost.BetReply;
import bzn.cluster.room.RoomHost.BetStatus;
import bzn.cluster.room.RoomHost.RoundReply;
import bzn.cluster.room.RoomIo;
import bzn.core.id.Uuid7Generator;
import bzn.journal.RoomLoad;
import bzn.journal.Snapshot;
import bzn.testkit.dst.DbResult;
import bzn.testkit.dst.Message;
import bzn.testkit.dst.SimClock;
import bzn.testkit.dst.SimNetwork;
import bzn.testkit.dst.SimNode;
import bzn.testkit.dst.Simulation;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.random.RandomGeneratorFactory;

/** Một node game trong mô phỏng: {@link NodeAgent} + các {@link RoomHost} thật, I/O qua DB giả và ví giả. */
final class ClusterNode extends SimNode {

    static final long LEASE_TTL_MS = 2_000;
    static final long RENEW_EVERY_MS = 500;
    static final long DB_TIMEOUT_MS = 800;
    static final long WALLET_TIMEOUT_MS = 600;

    private final Env env;
    private NodeAgent agent;
    private Uuid7Generator ids;
    private final Map<String, Consumer<Object>> walletPending = new TreeMap<>();
    private long walletSeq;

    ClusterNode(Simulation sim, SimNetwork net, String id, Env env) {
        super(sim, net, id);
        this.env = env;
    }

    @Override
    protected void onStart() {
        SimClock clock = sim.clock(0);
        ids = new Uuid7Generator(clock, RandomGeneratorFactory.of("L64X128MixRandom").create(sim.random().nextLong()));
        agent = new NodeAgent(new NodeAgent.Config(id, LEASE_TTL_MS, RENEW_EVERY_MS), clock, new Io());
        agent.start();
    }

    @Override
    protected void onCrash() {
        agent = null;
        walletPending.clear();
    }

    @Override
    protected void onMessage(Message m) {
        switch (m.payload()) {
            case PlaceBetMsg p -> agent.hosted(p.roomId()).ifPresentOrElse(
                    h -> h.submit(host -> host.placeBet(p.cmd(), new ReplyTo(m.from(), p.roomId(), p.reqId()))),
                    () -> send(m.from(), new BetReplyMsg(p.roomId(), p.reqId(),
                            new BetReply(p.cmd().actionId(), BetStatus.MOVED, null, 0))));
            case AdvanceMsg a -> agent.hosted(a.roomId()).ifPresentOrElse(
                    h -> h.submit(host -> host.advanceRound(new ReplyTo(m.from(), a.roomId(), 0))),
                    () -> send(m.from(), new RoundReplyMsg(a.roomId(), new RoundReply(true, 0, false))));
            case HoldResp r -> complete(r.reqId(), r);
            case CancelResp r -> complete(r.reqId(), r);
            default -> { }
        }
    }

    private void complete(String reqId, Object resp) {
        Consumer<Object> cb = walletPending.remove(reqId);
        if (cb != null) {
            cb.accept(resp);
        }
    }

    private void walletCall(Object req, String reqId, Consumer<Object> onResponse, Runnable onTimeout) {
        walletPending.put(reqId, onResponse);
        send("wallet", req);
        after(WALLET_TIMEOUT_MS, "wallet timeout " + reqId, () -> {
            if (walletPending.remove(reqId) != null) {
                onTimeout.run();
            }
        });
    }

    private final class Io implements NodeAgent.NodeIo {
        @Override
        public void renew(long sentAtMillis) {
            db("db").<Boolean>call("renew " + id, tx -> SimJournal.renew(tx, id, LEASE_TTL_MS), DB_TIMEOUT_MS,
                    r -> agent.onRenewed(r instanceof DbResult.Ok<Boolean>, sentAtMillis));
        }

        @Override
        public void scan() {
            db("db").<SimJournal.Scan>call("scan " + id, tx -> SimJournal.scan(tx, id), DB_TIMEOUT_MS, r -> {
                if (r instanceof DbResult.Ok<SimJournal.Scan> ok) {
                    agent.onScanned(ok.value().live(), ok.value().toClaim());
                }
            });
        }

        @Override
        public HostHandle open(long roomId) {
            HostHandle h = new HostHandle(roomId, Runnable::run);
            RoomIoImpl io = new RoomIoImpl(roomId, h);
            RoomHost host = new RoomHost(roomId, io, ids);
            io.host = host;
            h.bind(host);
            return h;
        }

        @Override
        public void release(long roomId, long epoch) {
            db("db").<Boolean>call("release " + roomId, tx -> SimJournal.release(tx, roomId, id, epoch),
                    DB_TIMEOUT_MS, r -> { });
        }

        @Override
        public void later(long delayMillis, Runnable action) {
            after(delayMillis, "agent", action);
        }
    }

    private final class RoomIoImpl implements RoomIo {
        private final long room;
        private final HostHandle handle;
        private RoomHost host;

        RoomIoImpl(long room, HostHandle handle) {
            this.room = room;
            this.handle = handle;
        }

        @Override
        public void fence(long roomId, long seenEpoch) {
            db("db").<Long>call("fence " + roomId + "@" + seenEpoch, tx -> SimJournal.fence(tx, roomId, id, seenEpoch),
                    DB_TIMEOUT_MS, r -> {
                        boolean ok = r instanceof DbResult.Ok<Long> v && v.value() != null;
                        if (ok) {
                            env.stats.fences++;
                        }
                        host.onFenced(ok ? OptionalLong.of(((DbResult.Ok<Long>) r).value()) : OptionalLong.empty());
                    });
        }

        @Override
        public void recover(long roomId, long afterSeq) {
            db("db").<RoomLoad>call("load " + roomId + ">" + afterSeq, tx -> SimJournal.load(tx, roomId, afterSeq),
                    DB_TIMEOUT_MS, r -> {
                        if (r instanceof DbResult.Ok<RoomLoad> ok) {
                            if (ok.value().snapshot() != null) {
                                env.stats.recoveriesFromSnapshot++;
                            }
                            host.onRecovered(new Recovery(ok.value().head(), ok.value().snapshot(),
                                    ok.value().entries(), false));
                        } else {
                            host.onRecovered(Recovery.failure());
                        }
                    });
        }

        @Override
        public void append(long roomId, long epoch, long expectedSeq, JournalRecord record) {
            db("db").<Long>call("append " + roomId + "@" + epoch + "#" + expectedSeq + " " + record,
                    tx -> SimJournal.append(tx, env.appendMode, roomId, epoch, expectedSeq, record), DB_TIMEOUT_MS,
                    r -> {
                        AppendOutcome o = switch (r) {
                            case DbResult.Ok<Long> ok when ok.value() != null -> new AppendOutcome.Committed(ok.value());
                            case DbResult.Ok<Long> ok -> new AppendOutcome.Lost();
                            case DbResult.Aborted<Long> a -> new AppendOutcome.Unknown();
                            case DbResult.Timeout<Long> t -> new AppendOutcome.Unknown();
                        };
                        if (o instanceof AppendOutcome.Lost) {
                            env.stats.lostAppends++;
                        } else if (o instanceof AppendOutcome.Unknown) {
                            env.stats.unknownAppends++;
                        }
                        host.onAppended(o);
                    });
        }

        @Override
        public void hold(Journaled<BetIntent> intent) {
            String reqId = id + "/w" + walletSeq++;
            UUID t = intent.value().transferId();
            walletCall(new HoldReq(reqId, room, intent.value(), host.epoch()), reqId,
                    resp -> host.onHoldResult(t, ((HoldResp) resp).outcome()),
                    () -> host.onHoldResult(t, HoldOutcome.UNKNOWN));
        }

        @Override
        public void cancel(Journaled<ExcludeDecision> decision) {
            String reqId = id + "/w" + walletSeq++;
            UUID t = decision.value().transferId();
            walletCall(new CancelReq(reqId, room, t, host.epoch()), reqId, resp -> host.onCancelResult(t, true),
                    () -> host.onCancelResult(t, false));
        }

        @Override
        public void saveSnapshot(long roomId, Snapshot snapshot) {
            db("db").<Boolean>call("snapshot " + roomId + "#" + snapshot.seq(),
                    tx -> SimJournal.saveSnapshot(tx, roomId, snapshot), DB_TIMEOUT_MS,
                    r -> host.onSnapshotSaved(r instanceof DbResult.Ok<Boolean>));
        }

        @Override
        public void release(long roomId, long epoch) {
            db("db").<Boolean>call("release " + roomId + "@" + epoch, tx -> SimJournal.release(tx, roomId, id, epoch),
                    DB_TIMEOUT_MS, r -> host.onReleased(r instanceof DbResult.Ok<Boolean> ok && ok.value()));
        }

        @Override
        public void reply(Object replyTo, RoomHost.Reply reply) {
            ReplyTo rt = (ReplyTo) replyTo;
            switch (reply) {
                case BetReply b -> send(rt.to(), new BetReplyMsg(rt.roomId(), rt.reqId(), b));
                case RoundReply r -> send(rt.to(), new RoundReplyMsg(rt.roomId(), r));
                case RoomHost.SettlementReply ignored -> throw new IllegalStateException("settlement outside this scenario");
                case RoomHost.SpinReply ignored -> throw new IllegalStateException("Unexpected instant reply in the round DST");
                case RoomHost.CommandReply ignored -> throw new IllegalStateException("Unexpected state reply in the round DST");
            }
        }

        @Override
        public void later(long delayMillis, Runnable action) {
            after(delayMillis, "room " + room, action);
        }

        @Override
        public void stopped(long roomId, RoomHost.Phase reason) {
            handle.markStopped();
            if (reason == RoomHost.Phase.HANDED_OFF) {
                env.stats.handoffs++;
            } else {
                env.stats.selfOrLostStops++;
            }
        }
    }
}
