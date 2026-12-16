package bzn.cell;

import bzn.cluster.room.TableRules;
import bzn.core.id.Uuid7;
import bzn.gateway.bus.NatsHeaders;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.TableAction;
import bzn.protocol.client.v1alpha1.TablePhase;
import bzn.protocol.client.v1alpha1.TableRequest;
import bzn.protocol.client.v1alpha1.TableView;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.protocol.internal.wallet.v1alpha1.EscrowCommand;
import bzn.protocol.internal.wallet.v1alpha1.EscrowEntry;
import bzn.protocol.internal.wallet.v1alpha1.EscrowExit;
import bzn.protocol.internal.wallet.v1alpha1.EscrowReply;
import bzn.protocol.internal.wallet.v1alpha1.EscrowResult;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Message;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

/** Mẫu hai ghế. Các thay đổi tiền chỉ chạy sau khi quyết định của bàn đã ghi bền. */
public final class DuelTable implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(DuelTable.class.getName());
    /** Môi trường tích hợp dùng module thử không ghim. Dịch vụ thật lấy mã ghim từ RoomCatalog. */
    public record Binding(String module, UUID pin, TableRules rules) {
        public Binding {
            Objects.requireNonNull(module);
            Objects.requireNonNull(rules);
        }
    }

    private final Map<Long, Binding> tables;
    private final DataSource db;
    private final WalletCommandClient wallet;
    private final TableJobs jobs = new TableJobs(32);
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("duel-rooms").factory());

    public DuelTable(DataSource db, WalletCommandClient wallet, Map<Long, Binding> bindings) {
        tables = Map.copyOf(bindings);
        this.db = db;
        this.wallet = wallet;
        worker.scheduleWithFixedDelay(this::run, 0, 100, TimeUnit.MILLISECONDS);
    }

    private static UUID uuid(String text) {
        var id = UUID.fromString(text);
        if (!Uuid7.isV7(id) || !id.toString().equalsIgnoreCase(text)) throw new IllegalArgumentException();
        return id;
    }

    static Envelope handle(DataSource db, Message message, Envelope frame, long user)
            throws SQLException, InvalidProtocolBufferException {
        long room = frame.getRoom();
        if (room <= 0 || !Long.toString(room).equals(message.getHeaders().getFirst(NatsHeaders.JOINED_ROOM))) {
            return LobbyRoutes.error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
        }
        var command = TableRequest.parseFrom(frame.getBody());
        var action = command.getAction();
        if (action == TableAction.UNRECOGNIZED || action == TableAction.TABLE_ACTION_UNSPECIFIED) {
            throw new IllegalArgumentException();
        }
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            if (!RequestUser.allowed(c, user, message)) return LobbyRoutes.error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
            if (!HostedRooms.allowed(c, message, room, user, action == TableAction.TABLE_ACTION_VIEW, true)) {
                return LobbyRoutes.error(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
            }
            if (action != TableAction.TABLE_ACTION_VIEW) {
                if (frame.getBody().size() > 256) throw new IllegalArgumentException();
                try (var send = c.prepareStatement("SELECT bzn_duel_act(?,?,?,?,?,?,?,?,?,?,?,?)")) {
                    send.setLong(1, room);
                    send.setLong(2, user);
                    send.setObject(3, uuid(command.getActionId()));
                    send.setInt(4, command.getActionValue());
                    send.setObject(5, uuid(command.getReservationId()));
                    send.setLong(6, command.getHand());
                    send.setInt(7, command.getChoice());
                    send.setInt(8, command.getCurrencyValue());
                    send.setLong(9, command.getBuyIn());
                    send.setLong(10, command.getStake());
                    send.setLong(11, command.getFee());
                    send.setBytes(12, command.toByteArray());
                    try (var r = send.executeQuery()) {
                        r.next();
                        int code = r.getInt(1);
                        if (code != 0) return LobbyRoutes.error(ErrorCode.forNumber(code));
                    }
                }
            }
            var reply = view(c, room, user);
            c.commit();
            return reply;
        }
    }

    /** Chỉ đọc lựa chọn của chính người đang hỏi. */
    private static Envelope view(Connection c, long room, long user) throws SQLException {
        try (var show = c.prepareStatement("""
                SELECT t.currency,t.buy_in,t.stake,t.fee,coalesce(h.hand_no,0),coalesce(h.expires_ms,0),
                       coalesce(p.phase,'SPECTATOR'),p.reservation_id,
                       CASE WHEN h.seat_a=p.entry_id THEN h.choice_a WHEN h.seat_b=p.entry_id THEN h.choice_b END,
                       p.returned,p.leave_requested
                FROM duel_table t
                LEFT JOIN LATERAL (SELECT * FROM duel_entry e WHERE e.room_id=t.room_id AND e.player=?
                   ORDER BY e.created_at DESC,e.entry_id DESC LIMIT 1) p ON true
                LEFT JOIN duel_hand h ON h.room_id=t.room_id AND h.hand_no=t.last_hand
                WHERE t.room_id=?
                """)) {
            show.setLong(1, user);
            show.setLong(2, room);
            try (var r = show.executeQuery()) {
                if (!r.next()) return LobbyRoutes.error(ErrorCode.ERROR_CODE_NOT_FOUND);
                var result = TableView.newBuilder().setCurrencyValue(r.getInt(1)).setBuyIn(r.getLong(2))
                        .setStake(r.getLong(3)).setFee(r.getLong(4)).setHand(r.getLong(5)).setExpiresAtMs(r.getLong(6))
                        .setPhase(TablePhase.valueOf("TABLE_PHASE_" + r.getString(7))).setMyChoice(r.getInt(9))
                        .setReturned(r.getLong(10)).setLeaving(r.getBoolean(11));
                if (r.getString(8) != null) result.setReservationId(r.getString(8));
                return Envelope.newBuilder().setBody(result.build().toByteString()).build();
            }
        }
    }

    private void run() {
        if (jobs.full()) return;
        try {
            for (long room : ready()) {
                if (worker.isShutdown() || jobs.full()) return;
                jobs.start(room, () -> runTable(room));
            }
        } catch (SQLException | RuntimeException failure) {
            if (!worker.isShutdown()) LOG.log(System.Logger.Level.WARNING, "Chưa quét được bàn", failure);
        }
    }

    private void runTable(long room) {
        try {
            for (var command : decide(room)) {
                if (worker.isShutdown()) return;
                var reply = wallet.escrow(command).get(5, TimeUnit.SECONDS);
                record(command, reply);
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            if (!worker.isShutdown()) LOG.log(System.Logger.Level.WARNING, "Bàn sẽ thử lại " + room, failure);
        }
    }

    private List<Long> ready() throws SQLException {
        var rooms = new ArrayList<Long>();
        try (var c = db.getConnection(); var query = c.prepareStatement("""
                SELECT room_id FROM duel_table t WHERE room_id=ANY(?) AND poll_at<=clock_timestamp()
                  AND EXISTS (SELECT FROM duel_entry e WHERE e.room_id=t.room_id AND phase NOT IN ('CLOSED','DECLINED'))
                ORDER BY poll_at,room_id LIMIT 32
                """)) {
            var ids = c.createArrayOf("bigint", tables.keySet().stream().filter(room -> !jobs.busy(room)).toArray(Long[]::new));
            try {
                query.setArray(1, ids);
                try (var rs = query.executeQuery()) {
                    while (rs.next()) rooms.add(rs.getLong(1));
                }
            } finally {
                ids.free();
            }
        }
        return rooms;
    }

    static void verifyBinding(Connection c, long room, Binding binding) throws SQLException {
        try (var check = c.prepareStatement("""
                SELECT 1 FROM room_module WHERE room_id=? AND module_id=? AND rules_version=?
                  AND binding_id IS NOT DISTINCT FROM ? FOR SHARE
                """)) {
            check.setLong(1, room);
            check.setString(2, binding.module());
            check.setInt(3, binding.rules().version());
            check.setObject(4, binding.pin(), java.sql.Types.OTHER);
            try (var match = check.executeQuery()) {
                if (!match.next()) throw new IllegalStateException("Gói bàn không còn hiệu lực");
            }
        }
    }

    static TableRules.Winner decideWinner(TableRules rules, int first, int second) {
        if (first == 0 || second == 0) return TableRules.Winner.DRAW;
        return Objects.requireNonNull(rules.winner(first, second), "Thiếu kết quả của luật bàn");
    }

    private List<EscrowCommand> decide(long room) throws SQLException {
        var jobs = new ArrayList<EscrowCommand>();
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            Binding binding = tables.get(room);
            verifyBinding(c, room, binding);
            try (var expire = c.prepareStatement("SELECT bzn_hosted_expire(?)")) {
                expire.setLong(1, room);
                expire.execute();
            }
            try (var tick = c.prepareStatement("SELECT bzn_duel_tick(?)")) {
                tick.setLong(1, room);
                tick.execute();
            }
            try (var pending = c.prepareStatement("""
                    SELECT entry_id,player,position,currency,buy_in,phase,refund_id FROM duel_entry
                     WHERE room_id=? AND phase IN ('FUNDING','RETURNING') ORDER BY position
                    """)) {
                pending.setLong(1, room);
                try (var r = pending.executeQuery()) {
                    while (r.next()) {
                        var command = EscrowCommand.newBuilder().setTableId(room);
                        if ("FUNDING".equals(r.getString(6))) {
                            command.setActionId(r.getString(1)).setBuyIn(EscrowEntry.newBuilder()
                                    .setPosition(r.getInt(3)).setUserId(r.getLong(2))
                                    .setCurrency(r.getInt(4)).setAmount(r.getLong(5)));
                        } else {
                            command.setActionId(r.getString(7)).setCashOut(EscrowExit.newBuilder()
                                    .setEntryId(r.getString(1)).setUserId(r.getLong(2)));
                        }
                        jobs.add(command.build());
                    }
                }
            }
            try (var hand = c.prepareStatement("""
                    SELECT h.decision_id,h.hand_no,h.seat_a,h.seat_b,h.choice_a,h.choice_b,e.stake,e.fee,
                           h.change_a,h.change_b,h.fee
                    FROM duel_hand h JOIN duel_entry e ON h.seat_a=e.entry_id
                    WHERE h.room_id=? AND NOT h.settled AND
                      (h.change_a IS NOT NULL OR (h.choice_a IS NOT NULL AND h.choice_b IS NOT NULL)
                       OR h.expires_ms<=floor(extract(epoch FROM clock_timestamp())*1000)::bigint)
                    """)) {
                hand.setLong(1, room);
                try (var r = hand.executeQuery()) {
                    if (r.next()) {
                        long a = r.getLong(9);
                        long b = r.getLong(10);
                        long fee = r.getLong(11);
                        if (r.getObject(9) == null) {
                            int first = r.getInt(5);
                            int second = r.getInt(6);
                            var outcome = decideWinner(binding.rules(), first, second);
                            if (outcome != TableRules.Winner.DRAW) {
                                boolean firstWins = outcome == TableRules.Winner.FIRST;
                                long stake = r.getLong(7);
                                fee = r.getLong(8);
                                a = firstWins ? stake - fee : -stake;
                                b = firstWins ? -stake : stake - fee;
                            }
                            try (var save = c.prepareStatement("""
                                    UPDATE duel_hand SET change_a=?,change_b=?,fee=? WHERE decision_id=?
                                    """)) {
                                save.setLong(1, a);
                                save.setLong(2, b);
                                save.setLong(3, fee);
                                save.setObject(4, r.getObject(1));
                                save.executeUpdate();
                            }
                        }
                        var outcome = EscrowResult.newBuilder().setRound(r.getLong(2)).setFee(fee)
                                .putChanges(r.getString(3), a).putChanges(r.getString(4), b);
                        jobs.add(EscrowCommand.newBuilder().setTableId(room).setActionId(r.getString(1))
                                .setSettle(outcome).build());
                    }
                }
            }
            c.commit();
        }
        return jobs;
    }

    private void record(EscrowCommand cmd, EscrowReply reply) throws SQLException {
        String phase = switch (reply.getStage()) {
            case STAGE_DECLINED -> "DECLINED";
            case STAGE_FUNDED -> "FUNDED";
            case STAGE_SETTLED -> "SETTLED";
            case STAGE_RETURNED -> "RETURNED";
            case STAGE_PENDING -> null;
            default -> throw new SQLException("Chưa có xác nhận ví");
        };
        if (phase == null) return;
        try (var c = db.getConnection(); var ack = c.prepareStatement("SELECT bzn_duel_ack(?,?,?,?)")) {
            ack.setLong(1, cmd.getTableId());
            ack.setObject(2, UUID.fromString(cmd.getActionId()));
            ack.setString(3, phase);
            ack.setLong(4, reply.getAmount());
            ack.execute();
        }
    }

    @Override
    public void close() {
        worker.shutdownNow();
        jobs.close();
    }
}
