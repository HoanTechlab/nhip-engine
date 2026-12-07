package bzn.cluster.dst;

import bzn.cluster.dst.Messages.BetReplyMsg;
import bzn.cluster.dst.Messages.PlaceBetMsg;
import bzn.cluster.room.RoomHost.BetReply;
import bzn.cluster.room.RoomHost.BetStatus;
import bzn.cluster.room.RoomHost.PlaceBet;
import bzn.testkit.dst.InvariantViolation;
import bzn.testkit.dst.Message;
import bzn.testkit.dst.SimNetwork;
import bzn.testkit.dst.SimNode;
import bzn.testkit.dst.Simulation;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Nhiều người chơi gộp lại: đặt cược vào phòng ngẫu nhiên, gửi lại CÙNG actionId tới node khác khi gặp MOVED hoặc
 * hết giờ chờ, cho tới khi có trả lời cuối cùng.
 */
final class Players extends SimNode {

    static final long RETRY_MS = 1_500;
    static final long INITIAL_BALANCE = 1_000;

    private record Pending(long room, PlaceBet cmd, long attempt) {
    }

    private final List<String> nodes;
    private final List<Long> rooms;
    private final int users;
    private final long betEveryMs;
    private final long stopNewAt;
    private final Checker checker;
    private final Env env;
    private final Map<UUID, Pending> pending = new LinkedHashMap<>();
    private final Map<UUID, BetReply> finals = new LinkedHashMap<>();
    private final Map<Long, Long> knownRound = new LinkedHashMap<>();
    private final Map<Long, String> guess = new LinkedHashMap<>();
    private long reqSeq;

    Players(Simulation sim, SimNetwork net, List<String> nodes, List<Long> rooms, int users, long betEveryMs,
            long stopNewAt, Checker checker, Env env) {
        super(sim, net, "players");
        this.nodes = nodes;
        this.rooms = rooms;
        this.users = users;
        this.betEveryMs = betEveryMs;
        this.stopNewAt = stopNewAt;
        this.checker = checker;
        this.env = env;
    }

    Map<UUID, Long> pending() {
        Map<UUID, Long> out = new LinkedHashMap<>();
        pending.forEach((a, p) -> out.put(a, p.room()));
        return out;
    }

    @Override
    protected void onStart() {
        loop();
    }

    private void loop() {
        if (sim.now() >= stopNewAt) {
            return;
        }
        long room = rooms.get(sim.random().nextInt(rooms.size()));
        UUID actionId = new UUID(sim.random().nextLong(), sim.random().nextLong());
        PlaceBet cmd = new PlaceBet(actionId, knownRound.getOrDefault(room, 1L), 1 + sim.random().nextInt(users), 1,
                sim.between(1, 300));
        env.stats.bets++;
        send(new Pending(room, cmd, 0));
        after(sim.between(1, 2 * betEveryMs), "bet", this::loop);
    }

    private void send(Pending p) {
        pending.put(p.cmd().actionId(), p);
        String node = guess.computeIfAbsent(p.room(), r -> nodes.get(sim.random().nextInt(nodes.size())));
        send(node, new PlaceBetMsg(p.room(), p.cmd(), reqSeq++));
        after(RETRY_MS, "retry " + p.cmd().actionId(), () -> {
            Pending now = pending.get(p.cmd().actionId());
            if (now != null && now.attempt() == p.attempt()) {
                guess.remove(p.room());
                send(new Pending(p.room(), p.cmd(), p.attempt() + 1));
            }
        });
    }

    @Override
    protected void onMessage(Message m) {
        if (!(m.payload() instanceof BetReplyMsg msg)) {
            return;
        }
        BetReply r = msg.reply();
        knownRound.merge(msg.roomId(), r.round(), Math::max);
        switch (r.status()) {
            case MOVED -> {
                env.stats.movedReplies++;
                Pending p = pending.get(r.actionId());
                if (p != null) {
                    guess.remove(msg.roomId());
                    long attempt = p.attempt() + 1;
                    pending.put(r.actionId(), new Pending(p.room(), p.cmd(), attempt));
                    after(sim.between(20, 200), "resend " + r.actionId(), () -> {
                        Pending now = pending.get(r.actionId());
                        if (now != null && now.attempt() == attempt) {
                            send(now);
                        }
                    });
                }
            }
            case MISMATCH, INVALID, UNAVAILABLE, RATE_LIMITED -> throw new InvariantViolation("unexpected reply " + r);
            case HELD, REJECTED, EXCLUDED, CLOSED -> {
                guess.put(msg.roomId(), m.from());
                BetReply before = finals.get(r.actionId());
                if (before != null) {
                    if (before.status() != r.status() || !java.util.Objects.equals(before.transferId(),
                            r.transferId())) {
                        throw new InvariantViolation("contradicting final replies " + before + " then " + r);
                    }
                    return;
                }
                checker.onClientFinal(msg.roomId(), r);
                finals.put(r.actionId(), r);
                pending.remove(r.actionId());
                switch (r.status()) {
                    case HELD -> env.stats.held++;
                    case REJECTED -> env.stats.rejected++;
                    case EXCLUDED -> env.stats.excluded++;
                    default -> env.stats.closed++;
                }
            }
        }
    }
}
