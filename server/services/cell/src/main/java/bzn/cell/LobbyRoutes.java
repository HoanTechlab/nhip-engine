package bzn.cell;

import bzn.core.time.Clock;
import bzn.gateway.bus.Subjects;
import bzn.protocol.client.v1alpha1.CurrencyDisplay;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.LobbyListRequest;
import bzn.protocol.client.v1alpha1.LobbyListResponse;
import bzn.protocol.client.v1alpha1.LobbyRoom;
import bzn.protocol.client.v1alpha1.RoomAvailability;
import bzn.protocol.client.v1alpha1.SeatGroup;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.common.v1alpha1.Error;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.protocol.internal.lobby.v1alpha1.GatewayPresence;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;

/** Một người có thể có nhiều phiên. Chỉ gateway xác thực mới đặt các header nội bộ. */
public final class LobbyRoutes implements AutoCloseable {
    private static final int PAGE = 50;
    private static final java.util.regex.Pattern MODULE = java.util.regex.Pattern.compile("[a-z][a-z0-9-]{0,62}");
    private static final String LIST_TEMPLATE = """
            SELECT m.room_id, m.module_id, m.game_id,
                   CASE WHEN d.room_id IS NULL THEN m.archetype ELSE 'table' END AS archetype,
                   m.rules_version, m.accepting, m.notice, d.currency, d.stake, d.buy_in, d.fee,
                   m.jackpot_id, m.fee_code, coalesce(d.finished,m.completed_rounds) AS completed_rounds,
                   m.cancelled_rounds, s.capacity, x.room_id IS NOT NULL AS hosted,
                   x.host_id IS NOT NULL AS occupied,x.active,coalesce(x.season,'') AS season,
                   coalesce(host.nickname,'') AS host_nickname,
                   CASE WHEN x.host_id IS NULL THEN 0 ELSE (
                       SELECT count(*) FROM lobby_seat seat WHERE seat.room_id=m.room_id
                         AND seat.confirmed AND seat.released_ms IS NULL
                   ) END AS seated_players,
                   x.team_count,x.replay_days,
                   l.expires_at > statement_timestamp() AS live, f.room_id IS NOT NULL AS fault,
                   (SELECT bzn_dr_admission_state()) AS admission
              FROM game_room_catalog m JOIN room_head h USING(room_id)
              LEFT JOIN room_seating s USING(room_id)
              LEFT JOIN duel_table d USING(room_id)
              LEFT JOIN hosted_room x USING(room_id)
              LEFT JOIN hosted_member host ON host.room_id=x.room_id AND host.user_id=x.host_id
              LEFT JOIN node_lease l ON l.node_id=h.owner_node
              LEFT JOIN room_faulted f ON f.room_id=m.room_id
             WHERE m.room_id > ?
               AND (x.invite_only IS NOT TRUE OR (x.host_id IS NULL AND NOT x.active))
               AND NOT EXISTS(SELECT FROM room_module stop WHERE stop.room_id=m.room_id AND stop.closed_at IS NOT NULL)
               %s
             ORDER BY m.room_id LIMIT ?
            """;
    private static final String LIST = LIST_TEMPLATE.formatted("");
    private static final String PUBLIC_ROOMS = LIST_TEMPLATE.formatted("AND m.module_id = ? AND x.host_id IS NOT NULL");
    private final Connection nats;
    private final DataSource db;
    private final Clock clock;
    private final RoomVoice voice;
    private final LobbyPresence presence = new LobbyPresence();
    private final Dispatcher updates;
    private final Dispatcher commands;
    private final RoomReports reports;
    private final HostedRooms hosted;
    // Tối đa 7 kết nối đồng thời cho sảnh, còn 5 trong nhóm 12 của RoomMain.
    private final LobbyPages catalog;
    private final List<CurrencyDisplay> currencies;
    private final LobbyJobs chat = new LobbyJobs("chat", 4, 320, 64);
    private final LobbyJobs seats = new LobbyJobs("seats", 2, 128, 64);
    // Báo hiệu thoại không chờ chat hay ghế. Khóa theo người nên tín hiệu của một máy vẫn giữ thứ tự.
    private final LobbyJobs voiceJobs;
    private static final long QUEUE_NANOS = 1_000_000_000L;

    public LobbyRoutes(Connection nats, DataSource db, Clock clock) {
        this(nats, db, clock, java.util.Map.of());
    }

    public LobbyRoutes(Connection nats, DataSource db, Clock clock, java.util.Map<Long, HostedRooms.Binding> matches) {
        this(nats, db, clock, matches, false);
    }

    /** Chỉ bộ kiểm thử trên loopback được dùng kết nối thoại trực tiếp. */
    public static LobbyRoutes localFixture(Connection nats, DataSource db, Clock clock,
                                            java.util.Map<Long, HostedRooms.Binding> matches) {
        return new LobbyRoutes(nats, db, clock, matches, true);
    }

    private LobbyRoutes(Connection nats, DataSource db, Clock clock, java.util.Map<Long, HostedRooms.Binding> matches,
                        boolean local) {
        currencies = CurrencyCatalog.parse(System.getenv("BZN_CURRENCY_DISPLAY"));
        this.nats = nats;
        voice = new RoomVoice(matches, clock, local);
        // Tối đa tám luồng chờ cấp quyền từ xa, vẫn còn hai luồng xử lý báo hiệu.
        voiceJobs = new LobbyJobs("voice", voice.remoteCredentials() ? 10 : 2, 512, 16);
        hosted = new HostedRooms(db, nats, matches, voice.enabled());
        this.db = db;
        this.clock = clock;
        catalog = new LobbyPages(clock, page -> execute(() -> list(page)).toByteArray(), nats::publish);
        updates = nats.createDispatcher(message -> {
            try {
                presence.accept(GatewayPresence.parseFrom(message.getData()), clock.nanos());
            } catch (InvalidProtocolBufferException ignored) {
                // Bản tin đầy đủ tiếp theo sẽ thay thế ảnh cũ.
            }
        });
        updates.subscribe(Subjects.PRESENCE);
        commands = nats.createDispatcher(this::onRequest);
        commands.subscribe(Subjects.LOBBY, "lobby-workers");
        reports = new RoomReports(db);
        reports.start();
    }

    private void onRequest(Message message) {
        String inbox = message.getReplyTo();
        if (inbox == null) {
            return;
        }
        try {
            long user = RequestUser.parse(message);
            if (message.getData().length > 64 * 1024) throw new IllegalArgumentException();
            var frame = Envelope.parseFrom(message.getData());
            if (frame.getFlags() != 0) throw new IllegalArgumentException();
            boolean accepted = switch (frame.getOp()) {
                case SystemOp.SYSTEM_OP_LOBBY_LIST_VALUE -> {
                    var request = LobbyListRequest.parseFrom(frame.getBody());
                    long after = request.getAfterRoomId();
                    String module = request.getPublicModuleId();
                    if (frame.getRoom() != 0 || after < 0 || (!module.isEmpty() && !MODULE.matcher(module).matches())) {
                        throw new IllegalArgumentException();
                    }
                    yield catalog.submit(new LobbyPages.Page(after, module), inbox);
                }
                case SystemOp.SYSTEM_OP_ROOM_CONTROL_VALUE, SystemOp.SYSTEM_OP_ROOM_LEAVE_VALUE ->
                        submit(inbox, seats, frame.getRoom() == 0 ? -user : frame.getRoom(),
                                () -> hosted.handle(message, frame, user));
                case SystemOp.SYSTEM_OP_MATCHMAKING_VALUE ->
                        submit(inbox, seats, -user, () -> hosted.matchmake(message, frame, user));
                case SystemOp.SYSTEM_OP_REPLAY_LIST_VALUE ->
                        submit(inbox, seats, -user, () -> MatchReplay.list(db, message, frame, user));
                case SystemOp.SYSTEM_OP_MATCH_REPLAY_VALUE ->
                        submit(inbox, seats, -user, () -> MatchReplay.page(db, message, frame, user));
                case SystemOp.SYSTEM_OP_ROOM_VOICE_VALUE ->
                        submit(inbox, voiceJobs, user, () -> voice.handle(db, nats, message, frame, user));
                case SystemOp.SYSTEM_OP_TEAM_CHAT_VALUE, SystemOp.SYSTEM_OP_TEAM_HISTORY_VALUE ->
                        submit(inbox, chat, frame.getRoom(), () -> TeamChat.handle(db, nats, message, frame, user));
                case SystemOp.SYSTEM_OP_TABLE_VALUE ->
                        submit(inbox, seats, frame.getRoom(), () -> DuelTable.handle(db, message, frame, user));
                case SystemOp.SYSTEM_OP_ROOM_SEATS_VALUE ->
                        submit(inbox, seats, frame.getRoom(), () -> RoomSeats.handle(db, message, frame, user));
                // Mã hợp lệ đều dương. Tách khóa người chơi khi tìm tự động khỏi khóa phòng khi chọn tay.
                case SystemOp.SYSTEM_OP_QUICK_SEAT_VALUE ->
                        submit(inbox, seats, -user, () -> QuickSeats.reserve(db, frame, user, RequestUser.issued(message)));
                case SystemOp.SYSTEM_OP_ROOM_CHAT_VALUE, SystemOp.SYSTEM_OP_LOBBY_CHAT_VALUE,
                     SystemOp.SYSTEM_OP_CHAT_HISTORY_VALUE, SystemOp.SYSTEM_OP_CHAT_MODERATE_VALUE ->
                        submit(inbox, chat, frame.getRoom(), () -> ManagedChat.handle(db, nats, message, frame, user));
                default -> throw new IllegalArgumentException();
            };
            if (!accepted) nats.publish(inbox, error(ErrorCode.ERROR_CODE_RATE_LIMITED).toByteArray());
        } catch (InvalidProtocolBufferException | IllegalArgumentException e) {
            nats.publish(inbox, error(ErrorCode.ERROR_CODE_INVALID_ARGUMENT).toByteArray());
        }
    }

    @FunctionalInterface
    private interface Command {
        Envelope run() throws InvalidProtocolBufferException, SQLException;
    }

    private boolean submit(String inbox, LobbyJobs jobs, long key, Command command) {
        long received = clock.nanos();
        return jobs.submit(key, () -> {
            var response = clock.nanos() - received >= QUEUE_NANOS
                    ? error(ErrorCode.ERROR_CODE_UNAVAILABLE) : execute(command);
            nats.publish(inbox, response.toByteArray());
        });
    }

    private static Envelope execute(Command command) {
        try {
            return command.run();
        } catch (InvalidProtocolBufferException | IllegalArgumentException e) {
            return error(ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
        } catch (SQLException e) {
            if ("BZ024".equals(e.getSQLState())) return error(ErrorCode.ERROR_CODE_STALE_STATE);
            return error(ErrorCode.ERROR_CODE_UNAVAILABLE);
        }
    }

    public long pageRequests() { return catalog.requests.sum(); }
    public long pageQueries() { return catalog.queries.sum(); }

    private Envelope list(LobbyPages.Page page) throws SQLException {
        long after = page.after();
        boolean scoped = !page.publicModuleId().isEmpty();
        var counts = presence.counts(clock.nanos());
        var result = LobbyListResponse.newBuilder().setOnlinePlayers(counts.online());
        if (after == 0) result.addAllCurrencies(currencies);
        try (var c = db.getConnection(); var query = c.prepareStatement(scoped ? PUBLIC_ROOMS : LIST)) {
            query.setQueryTimeout(2);
            query.setLong(1, after);
            if (scoped) query.setString(2, page.publicModuleId());
            query.setInt(scoped ? 3 : 2, PAGE + 1);
            try (var r = query.executeQuery()) {
                while (r.next()) {
                    if (result.getRoomsCount() == PAGE) {
                        result.setNextAfterRoomId(result.getRooms(PAGE - 1).getRoomId());
                        break;
                    }
                    long room = r.getLong("room_id");
                    var summary = LobbyRoom.newBuilder().setRoomId(room).setModuleId(r.getString("module_id"))
                            .setArchetype(r.getString("archetype")).setGameId(r.getLong("game_id"))
                            .setRulesVersion(r.getInt("rules_version")).setNotice(r.getString("notice"))
                            .setSeatCapacity(r.getInt("capacity"))
                            .setTeamCount(r.getInt("team_count")).setReplayDays(r.getInt("replay_days"))
                            .setMode(HostedRooms.mode(r.getInt("currency") != 0 || !"state".equals(r.getString("archetype")),
                                    r.getString("season"))).setSeason(r.getString("season"))
                            .setHosted(r.getBoolean("hosted")).setOccupied(r.getBoolean("occupied"))
                            .setHostNickname(r.getString("host_nickname")).setSeatedPlayers(r.getInt("seated_players"))
                            .setInMatch(r.getBoolean("active"))
                            .setJackpotId(r.getLong("jackpot_id"))
                            .setFeeCode(java.util.Objects.requireNonNullElse(r.getString("fee_code"), ""))
                            .setCompletedRounds(r.getLong("completed_rounds")).setCancelledRounds(r.getLong("cancelled_rounds"))
                            .setAvailability(availability(r)).setOnlinePlayers(counts.rooms().getOrDefault(room, 0));
                    if (summary.getSeatCapacity() > 0) {
                        summary.setSeatGroup(SeatGroup.newBuilder().setModuleId(summary.getModuleId())
                                .setRulesVersion(summary.getRulesVersion()).setCurrencyValue(r.getInt("currency"))
                                .setStake(r.getLong("stake")).setBuyIn(r.getLong("buy_in")).setFee(r.getLong("fee")));
                    }
                    result.addRooms(summary);
                }
            }
        }
        return Envelope.newBuilder().setBody(result.build().toByteString()).build();
    }

    private static RoomAvailability availability(ResultSet r) throws SQLException {
        if (r.getBoolean("fault")) {
            return RoomAvailability.ROOM_AVAILABILITY_FAULTED;
        }
        if (!r.getBoolean("live")) {
            return RoomAvailability.ROOM_AVAILABILITY_OFFLINE;
        }
        boolean money = !"state".equals(r.getString("archetype"));
        if (!r.getBoolean("accepting") || money && "blocked".equals(r.getString("admission"))) {
            return RoomAvailability.ROOM_AVAILABILITY_MAINTENANCE;
        }
        return money && "limited".equals(r.getString("admission"))
                ? RoomAvailability.ROOM_AVAILABILITY_LIMITED : RoomAvailability.ROOM_AVAILABILITY_ONLINE;
    }

    static Envelope error(ErrorCode code) {
        return Envelope.newBuilder().setError(Error.newBuilder().setCode(code)
                .setRetryAfterMs(code == ErrorCode.ERROR_CODE_RATE_LIMITED ? 1_000 : 0)).build();
    }

    @Override
    public void close() {
        nats.closeDispatcher(commands);
        catalog.stopAccepting();
        chat.stopAccepting();
        seats.stopAccepting();
        voiceJobs.stopAccepting();
        nats.closeDispatcher(updates);
        reports.close();
        catalog.close();
        chat.close();
        seats.close();
        voiceJobs.close();
        voice.close();
        hosted.close();
    }
}
