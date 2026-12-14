package bzn.cluster.room;

import bzn.cluster.room.RoomHost.PlaySpin;
import bzn.cluster.room.RoomHost.SpinReply;
import bzn.cluster.room.RoomHost.SpinStatus;
import bzn.core.id.Uuid7Generator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Lượt tức thời. Chỉ chuẩn bị sự kiện và trả lời, không sở hữu hàng ghi hoặc gọi ví. */
final class InstantRoom {
    private final InstantRules rules;
    private final Uuid7Generator ids;
    private final RoomIo io;
    private final long roomId;
    private final Map<UUID, PlaySpin> queuedActions = new LinkedHashMap<>();
    private final Map<UUID, List<Object>> waiters = new LinkedHashMap<>();

    InstantRoom(InstantRules rules, Uuid7Generator ids, RoomIo io, long roomId) {
        this.rules = rules;
        this.ids = ids;
        this.io = io;
        this.roomId = roomId;
    }

    int pendingCount() {
        return queuedActions.size();
    }

    boolean queued(UUID action) {
        return queuedActions.containsKey(action);
    }

    void committed(UUID action) {
        queuedActions.remove(action);
    }

    void denied(UUID action, boolean limited) {
        queuedActions.remove(action);
        answerSpin(action, new SpinReply(limited ? SpinStatus.RATE_LIMITED : SpinStatus.UNAVAILABLE, null, 0));
    }

    void resolved(BetLedger.Spin spin) {
        answerSpin(spin.intent().actionId(), spinReply(spin));
    }

    void abandon(SpinStatus status) {
        queuedActions.clear();
        List.copyOf(waiters.keySet()).forEach(id -> answerSpin(id, new SpinReply(status, null, 0)));
    }

    private void waitForSpin(PlaySpin cmd, Object target) {
        var list = waiters.computeIfAbsent(cmd.actionId(), k -> new ArrayList<>());
        if (list.size() < RoomHost.MAX_WAITERS) {
            list.add(target);
        } else {
            io.reply(target, new SpinReply(SpinStatus.RATE_LIMITED, null, 0));
        }
    }

    JournalRecord prepare(PlaySpin cmd, Object replyTo, BetLedger ledger, boolean atCapacity) {
        var existing = ledger.spinByAction(cmd.actionId());
        if (existing != null) {
            var intent = existing.intent();
            if (intent.userId() != cmd.userId() || intent.currency() != cmd.currency()
                    || intent.amount() != cmd.amount() || !intent.parametersHash().equals(cmd.parametersHash())) {
                io.reply(replyTo, new SpinReply(SpinStatus.MISMATCH, null, 0));
            } else if (existing.outcome() != null) {
                io.reply(replyTo, spinReply(existing));
            } else {
                waitForSpin(cmd, replyTo);
            }
            return null;
        }
        var queued = queuedActions.get(cmd.actionId());
        if (queued != null && !queued.equals(cmd)) {
            io.reply(replyTo, new SpinReply(SpinStatus.MISMATCH, null, 0));
            return null;
        }
        if (queued != null) {
            waitForSpin(cmd, replyTo);
            return null;
        }
        boolean accepted;
        try {
            accepted = cmd.amount() > 0 && rules.accepts(cmd.currency(), cmd.amount(), cmd.parameters());
        } catch (IllegalArgumentException invalid) {
            accepted = false;
        } catch (RuntimeException ruleError) {
            io.ruleRejected(roomId, "instant.accepts", ruleError);
            io.reply(replyTo, new SpinReply(SpinStatus.UNAVAILABLE, null, 0));
            return null;
        }
        if (!accepted) {
            io.reply(replyTo, new SpinReply(SpinStatus.INVALID, null, 0));
            return null;
        }
        if (atCapacity) {
            io.reply(replyTo, new SpinReply(SpinStatus.RATE_LIMITED, null, 0));
            return null;
        }
        // Module có thể từ chối tham số chi tiết. Chỉ đưa lệnh vào hàng chờ khi đã có kết quả hợp lệ.
        InstantRules.Draw draw;
        try {
            draw = rules.draw(cmd.currency(), cmd.amount(), cmd.parameters());
        } catch (IllegalArgumentException invalid) {
            io.reply(replyTo, new SpinReply(SpinStatus.INVALID, null, 0));
            return null;
        } catch (RuntimeException ruleError) {
            // Chưa ghi gì: chỉ lượt này không chơi được, client gửi lại cùng mã sau.
            io.ruleRejected(roomId, "instant.draw", ruleError);
            io.reply(replyTo, new SpinReply(SpinStatus.UNAVAILABLE, null, 0));
            return null;
        }
        var spin = new SpinIntent(ids.next(), cmd.actionId(), cmd.userId(), cmd.currency(), cmd.amount(),
                draw, rules.version(), cmd.parametersHash());
        var record = BetRoomCodec.spin(ids.next(), spin);
        queuedActions.put(cmd.actionId(), cmd);
        waitForSpin(cmd, replyTo);
        return record;
    }

    static SpinReply spinReply(BetLedger.Spin spin) {
        var status = switch (spin.outcome().status()) {
            case PAID -> SpinStatus.COMMITTED;
            case REJECTED -> SpinStatus.REJECTED;
            case MISMATCH -> SpinStatus.MISMATCH;
            case EXPIRED -> SpinStatus.EXPIRED;
            case UNKNOWN -> throw new IllegalStateException("unresolved spin reply");
        };
        return new SpinReply(status, spin.intent(), spin.outcome().jackpot());
    }

    private void answerSpin(UUID action, SpinReply reply) {
        var targets = waiters.remove(action);
        if (targets != null) {
            targets.forEach(target -> io.reply(target, reply));
        }
    }
}
