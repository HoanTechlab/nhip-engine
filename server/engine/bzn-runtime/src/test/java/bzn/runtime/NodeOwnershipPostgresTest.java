package bzn.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.cluster.node.HostHandle;
import bzn.cluster.node.NodeAgent;
import bzn.cluster.node.Rendezvous;
import bzn.cluster.room.BetLedger;
import bzn.cluster.room.BetRoomCodec;
import bzn.cluster.room.RoomHost;
import bzn.cluster.room.RoomHost.BetReply;
import bzn.cluster.room.RoomHost.BetStatus;
import bzn.cluster.room.RoomHost.Phase;
import bzn.cluster.room.RoomHost.PlaceBet;
import bzn.cluster.room.StateRules;
import bzn.journal.JdbcJournalStore;
import bzn.journal.JournalSchema;
import bzn.journal.JournalStore;
import bzn.journal.RoomHead;
import bzn.testkit.containers.BznContainers;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Node thật ({@link RuntimeNode} + {@link NodeAgent}) trên PostgreSQL 18.7: T-S1-7 trao phòng có kế hoạch khi có node
 * mới, và giành lại phòng khi một node chết (lease hết hạn).
 */
class NodeOwnershipPostgresTest {

    private static final PostgreSQLContainer PG = BznContainers.postgres();
    private static HikariDataSource ds;
    private static HikariDataSource leases;
    private static JournalStore store;
    private static final long TTL_MS = 2_000;
    private static final long RENEW_MS = 200;

    private final List<Throwable> errors = new CopyOnWriteArrayList<>();
    private final List<String> stops = new CopyOnWriteArrayList<>();
    private final List<RuntimeNode> nodes = new ArrayList<>();
    private final TestWallet wallet = new TestWallet();

    @BeforeAll
    static void start() {
        PG.start();
        var source = new PGSimpleDataSource();
        source.setUrl(PG.getJdbcUrl());
        source.setUser(PG.getUsername());
        source.setPassword(PG.getPassword());
        ds = pool(source, 12);
        leases = pool(source, 1);
        JournalSchema.migrate(ds);
        store = new JdbcJournalStore(ds, Map.of(), leases);
    }

    private static HikariDataSource pool(PGSimpleDataSource source, int size) {
        var config = new HikariConfig();
        config.setDataSource(source);
        config.setMaximumPoolSize(size);
        config.setConnectionTimeout(2_000);
        return new HikariDataSource(config);
    }

    @AfterAll
    static void stop() {
        if (leases != null) leases.close();
        if (ds != null) ds.close();
        PG.stop();
    }

    @BeforeEach
    void clean() throws SQLException {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("TRUNCATE ranked_ticket, ranked_pair, ranked_skill, hosted_team_message, hosted_team, hosted_frame, hosted_standing, hosted_score, hosted_removal, hosted_action, hosted_vote, hosted_match, hosted_invite, hosted_member, hosted_room, duel_action, duel_hand, duel_entry, duel_table, lobby_seat, room_seating, room_report_cursor, room_event_history, room_package_history, room_receipt, room_fault, room_module, room_placement, room_head, room_journal, room_snapshot, node_lease");
        }
    }

    @AfterEach
    void closeNodes() {
        nodes.forEach(RuntimeNode::close);
        assertThat(errors).isEmpty();
    }

    private RuntimeNode node(String name) {
        RuntimeNode n = new RuntimeNode(new NodeAgent.Config(name, TTL_MS, RENEW_MS), "c1", store, wallet.port(name),
                HostRig::deliver, (node, room, reason) -> stops.add(node + ":" + room + ":" + reason), errors::add);
        nodes.add(n);
        n.start();
        return n;
    }

    private static <T> T onRoom(HostHandle h, Function<RoomHost, T> f) {
        CompletableFuture<T> out = new CompletableFuture<>();
        h.submit(host -> out.complete(f.apply(host)));
        return out.orTimeout(10, TimeUnit.SECONDS).join();
    }

    private static Optional<HostHandle> route(RuntimeNode n, long room) {
        return n.route(room).orTimeout(10, TimeUnit.SECONDS).join();
    }

    private static boolean serving(RuntimeNode n, long room) {
        return route(n, room).map(h -> onRoom(h, RoomHost::phase) == Phase.SERVING).orElse(false);
    }

    private static RoomHost.Reply send(HostHandle h, Function<HostRig.Slot, java.util.function.Consumer<RoomHost>> cmd) {
        HostRig.Slot s = new HostRig.Slot();
        h.submit(cmd.apply(s));
        return s.future().orTimeout(15, TimeUnit.SECONDS).join();
    }

    private static BetReply place(RuntimeNode n, long room, PlaceBet bet) {
        HostHandle h = route(n, room).orElseThrow(() -> new AssertionError(n.node() + " does not host " + room));
        return (BetReply) send(h, s -> host -> host.placeBet(bet, s));
    }

    private static RoomHost.RoundReply advance(RuntimeNode n, long room) {
        HostHandle h = route(n, room).orElseThrow();
        return (RoomHost.RoundReply) send(h, s -> host -> host.advanceRound(s));
    }

    private static Map<UUID, BetLedger.Status> statuses(RuntimeNode n, long room) {
        return onRoom(route(n, room).orElseThrow(), host -> {
            Map<UUID, BetLedger.Status> m = new TreeMap<>();
            host.ledger().bets().forEach(b -> m.put(b.intent().transferId(), b.status()));
            return m;
        });
    }

    private static void await(String what, java.util.function.BooleanSupplier c) {
        Await.until(Duration.ofSeconds(20), c, what);
    }

    private static List<Short> kindsByEpoch(long room, long epoch) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT kind FROM room_journal WHERE room_id = ? AND owner_epoch = ? ORDER BY seq")) {
            ps.setLong(1, room);
            ps.setLong(2, epoch);
            List<Short> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getShort(1));
                }
            }
            return out;
        }
    }

    private static boolean snapshotAt(long room, long seq) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT 1 FROM room_snapshot WHERE room_id = ? AND seq = ?")) {
            ps.setLong(1, room);
            ps.setLong(2, seq);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private RuntimeNode stateNode(String name, long room) {
        var rules = new StateRules() {
            public byte[] initialState() {
                return new byte[]{0, 0};
            }

            public Transition apply(byte[] state, long user, int command, byte[] payload) {
                state[0] += payload[0];
                state[1] += (byte) user;
                return new Transition(state, new byte[]{state[1]});
            }

            public byte[] view(byte[] state) {
                return new byte[]{state[0]};
            }
        };
        var n = new RuntimeNode(new NodeAgent.Config(name, TTL_MS, RENEW_MS), "c1", store,
                id -> new RuntimeNode.RoomConfig(rules, null, ignored -> { }), HostRig::deliver,
                (node, id, stop) -> { }, errors::add, () -> true, Set.of(room));
        nodes.add(n);
        n.start();
        return n;
    }

    @Test
    void customStateAndPrivateReceiptsSurvivePlannedHandoffWithoutWallet() throws SQLException {
        long room = LongStream.rangeClosed(1, 64)
                .filter(id -> Rendezvous.winner(id, List.of("state-a", "state-b")).equals("state-b"))
                .findFirst().orElseThrow();
        store.createRoom(room);
        store.createRoom(100);
        var a = stateNode("state-a", room);
        await("state-a nhận phòng", () -> serving(a, room));
        assertThat(route(a, 100)).isEmpty();
        var action = UUID.randomUUID();
        var first = (RoomHost.CommandReply) send(route(a, room).orElseThrow(),
                s -> h -> h.command(action, 9, 0, 1, new byte[]{2}, s));
        assertThat(first.status()).isEqualTo(RoomHost.CommandStatus.COMMITTED);
        assertThat(first.version()).isOne();
        assertThat(first.payload()).containsExactly(9);

        var b = stateNode("state-b", room);
        await("state-b nhận lại phòng", () -> serving(b, room));
        assertThat(snapshotAt(room, 2)).isTrue();
        var owner = route(b, room).orElseThrow();
        assertThat(onRoom(owner, RoomHost::lastSeq)).isEqualTo(2);
        assertThat(onRoom(owner, RoomHost::stateVersion)).isOne();
        assertThat(onRoom(owner, RoomHost::publicState)).containsExactly(2);
        var replay = (RoomHost.CommandReply) send(owner, s -> h -> h.command(action, 9, 0, 1, new byte[]{2}, s));
        assertThat(replay.version()).isOne();
        assertThat(replay.payload()).containsExactly(9);
        var second = (RoomHost.CommandReply) send(owner,
                s -> h -> h.command(UUID.randomUUID(), 7, 1, 1, new byte[]{3}, s));
        assertThat(second.version()).isEqualTo(3);
        assertThat(second.payload()).containsExactly(16);
        assertThat(onRoom(owner, RoomHost::publicState)).containsExactly(5);
        assertThat(errors).isEmpty();
    }

    @Test
    void archivedCommandsReplayButWrongOwnerAndNewStaleRequestsNeverCommit() {
        store.createRoom(1);
        var node = stateNode("state-only", 1);
        await("phòng trạng thái sẵn sàng", () -> serving(node, 1));
        var owner = route(node, 1).orElseThrow();
        var invalid = (RoomHost.CommandReply) send(owner,
                s -> h -> h.command(UUID.randomUUID(), 1, 0, 1, new byte[32769], s));
        assertThat(invalid.status()).isEqualTo(RoomHost.CommandStatus.INVALID);
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        for (int i = 0; i < 65; i++) {
            UUID id = i == 0 ? first : i == 1 ? second : UUID.randomUUID();
            int expected = i;
            var accepted = (RoomHost.CommandReply) send(owner,
                    s -> h -> h.command(id, 1, expected, 1, new byte[]{1}, s));
            assertThat(accepted.version()).isEqualTo(i + 1);
        }
        var evicted = (RoomHost.CommandReply) send(owner, s -> h -> h.command(first, 1, 0, 1, new byte[]{1}, s));
        assertThat(evicted.status()).isEqualTo(RoomHost.CommandStatus.COMMITTED);
        assertThat(evicted.version()).isOne();
        assertThat(evicted.payload()).containsExactly(1);
        var other = (RoomHost.CommandReply) send(owner, s -> h -> h.command(first, 2, 0, 1, new byte[]{1}, s));
        assertThat(other.status()).isEqualTo(RoomHost.CommandStatus.MISMATCH);
        assertThat(other.payload()).isEmpty();
        var stale = (RoomHost.CommandReply) send(owner,
                s -> h -> h.command(UUID.randomUUID(), 1, 0, 1, new byte[]{1}, s));
        assertThat(stale.status()).isEqualTo(RoomHost.CommandStatus.STALE);
        var retained = (RoomHost.CommandReply) send(owner, s -> h -> h.command(second, 1, 1, 1, new byte[]{1}, s));
        assertThat(retained.status()).isEqualTo(RoomHost.CommandStatus.COMMITTED);
        assertThat(retained.version()).isEqualTo(2);
        assertThat(onRoom(owner, RoomHost::lastSeq)).isEqualTo(65);
        assertThat(errors).isEmpty();
    }

    @Test
    void drainParksOnlyCleanRoomsAndFencesStaleClaimsUntilReopened() throws SQLException {
        store.createRoom(71);
        store.createRoom(72);
        try (var c = ds.getConnection(); var sql = c.createStatement()) {
            sql.execute("""
                    INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms)
                    VALUES(71,'manual',1,'manual',1,0),(72,'manual',1,'manual',1,0)
                    """);
            var engine = node("drain");
            await("chủ nhận cả hai phòng", () -> serving(engine, 71) && serving(engine, 72));
            var held = place(engine, 72, HostRig.bet(1, 1, 100));
            assertThat(held.status()).isEqualTo(BetStatus.HELD);
            sql.execute("SELECT bzn_control_room(72,'DRAIN','','Dừng phòng còn tiền')");
            sql.execute("SELECT bzn_control_room(71,'DRAIN','','Dừng phòng sạch')");
            await("trả phòng sạch", () -> store.head(71).orElseThrow().ownerNode() == null);
            var parked = store.head(71).orElseThrow();
            assertThat(store.readAfter(71, 0).getLast().payload()).containsExactly(1, 1);
            assertThat(store.roomsToClaim("drain")).extracting(RoomHead::roomId).doesNotContain(71L);
            assertThat(store.fence(71, "late", parked.ownerEpoch())).isEmpty();
            try (var result = sql.executeQuery("SELECT bzn_room_fence(71,'late',owner_epoch) IS NULL FROM room_head WHERE room_id=71")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getBoolean(1)).isTrue();
            }
            assertThat(store.append(71, parked.ownerEpoch(), parked.lastSeq(),
                    UUID.randomUUID(), BetRoomCodec.HANDOFF_READY, new byte[]{1})).isEmpty();
            sql.execute("SELECT bzn_control_room(71,'CLOSE','','Đã trả phòng')");
            assertThat(store.fence(71, "late", parked.ownerEpoch())).isEmpty();
            assertThat(store.roomsToClaim("drain")).extracting(RoomHead::roomId).doesNotContain(71L);
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    sql.execute("SELECT bzn_control_room(71,'DRAIN','','Lặp lại')"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("already closed");
            assertThat(store.head(72).orElseThrow().ownerNode()).isEqualTo("drain");
            assertThat(statuses(engine, 72)).containsEntry(held.transferId(), BetLedger.Status.HELD);
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    sql.execute("SELECT bzn_control_room(72,'CLOSE','','Còn tiền')"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("not drained");
            sql.execute("SELECT bzn_control_room(71,'OPEN','','Nhận lại')");
            await("nhận lại với thế hệ mới", () -> serving(engine, 71)
                    && store.head(71).orElseThrow().ownerEpoch() > parked.ownerEpoch());
            var next = HostRig.bet(2, 3, 100);
            assertThat(place(engine, 71, next).status()).isEqualTo(BetStatus.HELD);
            assertThat(place(engine, 71, next).status()).isEqualTo(BetStatus.HELD);
            assertThat(store.readAfter(71, parked.lastSeq())).extracting(e -> e.kind())
                    .containsExactly(BetRoomCodec.ROUND_OPENED, BetRoomCodec.BET_INTENT, BetRoomCodec.BET_HELD);
            assertThat(errors).isEmpty();
        }
    }

    @Test
    void onlyAConfirmedDrainRestartsAfterAnotherOwnerDiesBeforeOpening() throws SQLException {
        try (var c = ds.getConnection(); var sql = c.createStatement()) {
            for (long room : List.of(74L, 75L)) {
                store.createRoom(room);
                sql.execute("""
                        INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms)
                        VALUES(%d,'manual',1,'manual',1,0)
                        """.formatted(room));
                long before = store.fence(room, "old", 0).orElseThrow();
                var locked = BetRoomCodec.locked(UUID.randomUUID(), 1);
                assertThat(store.append(room, before, 0, locked.recordId(), locked.kind(), locked.payload())).hasValue(1);
                if (room == 74) sql.execute("SELECT bzn_control_room(74,'DRAIN','','Bảo trì')");
                var marker = BetRoomCodec.handoffReady(UUID.randomUUID());
                byte[] payload = room == 74 ? new byte[]{1, 1} : marker.payload();
                assertThat(store.append(room, before, 1, marker.recordId(), marker.kind(), payload)).hasValue(2);
                assertThat(store.release(room, "old", before)).isTrue();
                if (room == 74) sql.execute("SELECT bzn_control_room(74,'OPEN','','Mở lại')");
                // Không có ảnh chụp. Chủ trung gian dừng ngay sau khi giành quyền, chưa ghi thêm gì.
                long middle = store.fence(room, "stalled", before).orElseThrow();
                assertThat(store.load(room, 0).orElseThrow().resumeAfterDrain()).isEqualTo(room == 74);
                assertThat(store.release(room, "stalled", middle)).isTrue();
            }
            var engine = node("next");
            await("nhận lại hai phòng", () -> serving(engine, 74) && serving(engine, 75));
            assertThat(onRoom(route(engine, 74).orElseThrow(), RoomHost::betsOpen)).isTrue();
            assertThat(onRoom(route(engine, 75).orElseThrow(), RoomHost::betsOpen)).isFalse();
            assertThat(store.readAfter(74, 2)).extracting(e -> e.kind()).containsExactly(BetRoomCodec.ROUND_OPENED);
            assertThat(store.readAfter(75, 2)).isEmpty();
            assertThat(store.load(74, 0).orElseThrow().resumeAfterDrain()).isFalse();
            assertThat(wallet.holdEffects()).isZero();
        }
    }

    @Test
    void oldHandoffWithoutConfirmationIsInsufficientForClosure() throws SQLException {
        store.createRoom(73);
        try (var c = ds.getConnection(); var sql = c.createStatement()) {
            sql.execute("""
                    INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms)
                    VALUES(73,'manual',1,'manual',1,0)
                    """);
            var epoch = store.fence(73, "before", 0).orElseThrow();
            var record = BetRoomCodec.handoffReady(UUID.randomUUID());
            assertThat(store.append(73, epoch, 0, record.recordId(), record.kind(), record.payload())).hasValue(1);
            assertThat(store.release(73, "before", epoch)).isTrue();
            sql.execute("SELECT bzn_control_room(73,'DRAIN','','Thử bàn giao cũ')");
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    sql.execute("SELECT bzn_control_room(73,'CLOSE','','Thiếu xác nhận')"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("not drained");
            assertThat(store.roomsToClaim("next")).extracting(RoomHead::roomId).contains(73L);
            assertThat(store.fence(73, "next", epoch)).hasValue(epoch + 1);
        }
    }

    @Test
    void nodeRenewsWhenAllRoomConnectionsAreBusy() throws SQLException {
        var busy = new java.util.ArrayList<Connection>();
        try {
            for (int i = 0; i < ds.getMaximumPoolSize(); i++) busy.add(ds.getConnection());
            store.renewNode("reserved", "c1", 5_000);
        } finally {
            for (var c : busy) c.close();
        }
        assertThat(store.liveNodes("c1")).containsExactly("reserved");
    }

    @Test
    void ts1_7_plannedHandoffBetweenRoundsKeepsEveryBet() throws SQLException {
        List<Long> rooms = List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L);
        rooms.forEach(store::createRoom);
        RuntimeNode a = node("node-a");
        await("node-a serves all rooms", () -> rooms.stream().allMatch(r -> serving(a, r)));

        Map<Long, Map<UUID, BetLedger.Status>> before = new TreeMap<>();
        Map<Long, List<PlaceBet>> placed = new TreeMap<>();
        long user = 1;
        for (long r : rooms) {
            List<PlaceBet> bets = List.of(HostRig.bet(1, user++, 100), HostRig.bet(1, user++, 100));
            for (PlaceBet b : bets) {
                assertThat(place(a, r, b).status()).isEqualTo(BetStatus.HELD);
            }
            placed.put(r, bets);
            assertThat(advance(a, r).moved()).isFalse(); // khoá cược: ranh giới giữa hai ván
            before.put(r, statuses(a, r));
        }

        RuntimeNode b = node("node-b");
        List<String> both = List.of("node-a", "node-b");
        List<Long> moving = rooms.stream().filter(r -> Rendezvous.winner(r, both).equals("node-b")).toList();
        assertThat(moving).isNotEmpty().hasSizeLessThan(rooms.size());
        await("moved rooms served by node-b", () -> moving.stream().allMatch(r -> serving(b, r)));

        for (long r : rooms) {
            RoomHead h = store.head(r).orElseThrow();
            if (moving.contains(r)) {
                assertThat(route(a, r)).isEmpty();
                assertThat(h.ownerNode()).isEqualTo("node-b");
                assertThat(h.ownerEpoch()).isEqualTo(2);
                assertThat(statuses(b, r)).isEqualTo(before.get(r)); // không mất, không thêm cược
                List<Short> old = kindsByEpoch(r, 1);
                assertThat(old.getLast()).isEqualTo(BetRoomCodec.HANDOFF_READY);
                assertThat(snapshotAt(r, old.size())).isTrue(); // chủ mới nạp ảnh chụp tại HANDOFF_READY
                assertThat(stops).contains("node-a:" + r + ":" + Phase.HANDED_OFF);
            } else {
                assertThat(serving(a, r)).isTrue();
                assertThat(h.ownerEpoch()).isEqualTo(1);
            }
        }
        assertThat(stops).allMatch(s -> s.endsWith(Phase.HANDED_OFF.name()));

        // Người chơi: lệnh cũ gửi lại cùng actionId tới chủ mới trả đúng kết quả cũ; ván mới đặt cược bình thường.
        long next = user;
        for (long r : moving) {
            PlaceBet old = placed.get(r).getFirst();
            BetReply again = place(b, r, old);
            assertThat(again.status()).isEqualTo(BetStatus.HELD);
            assertThat(before.get(r)).containsKey(again.transferId());
            assertThat(advance(b, r).moved()).isFalse(); // mở ván 2
            await("round 2 open in room " + r, () -> onRoom(route(b, r).orElseThrow(), h -> h.ledger().open()));
            assertThat(place(b, r, HostRig.bet(2, next, 50)).status()).isEqualTo(BetStatus.HELD);
        }
        assertThat(wallet.holdEffects()).isEqualTo(2L * rooms.size() + moving.size());
    }

    @Test
    void deadNodeRoomsAreReclaimedAfterLeaseExpiry() {
        List<Long> rooms = List.of(11L, 12L, 13L, 14L);
        rooms.forEach(store::createRoom);
        RuntimeNode c = node("node-c");
        await("node-c serves all rooms", () -> rooms.stream().allMatch(r -> serving(c, r)));
        Map<Long, Map<UUID, BetLedger.Status>> before = new TreeMap<>();
        for (long r : rooms) {
            assertThat(place(c, r, HostRig.bet(1, 100 + r, 10)).status()).isEqualTo(BetStatus.HELD);
            before.put(r, statuses(c, r));
        }
        RuntimeNode d = node("node-d");
        // node-c chết: không trao phòng, không trả phòng; lease của nó hết hạn theo đồng hồ DB.
        long died = System.nanoTime();
        c.close();
        nodes.remove(c);
        await("node-d serves all rooms", () -> rooms.stream().allMatch(r -> serving(d, r)));
        long recoveryMs = (System.nanoTime() - died) / 1_000_000;
        System.out.printf("rooms recovered %d ms after node death (lease TTL %d ms, renew %d ms)%n", recoveryMs,
                TTL_MS, RENEW_MS);
        assertThat(recoveryMs).as("SLO 1.2: room recovery after node loss").isLessThan(10_000);
        for (long r : rooms) {
            assertThat(store.head(r).orElseThrow().ownerNode()).isEqualTo("node-d");
            assertThat(statuses(d, r)).isEqualTo(before.get(r));
        }
    }
}
