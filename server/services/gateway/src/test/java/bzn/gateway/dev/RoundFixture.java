package bzn.gateway.dev;

import bzn.cell.DuelTable;
import bzn.cell.EscrowRoutes;
import bzn.cell.JackpotPublisher;
import bzn.cell.LobbyRoutes;
import bzn.cell.MatchLoop;
import bzn.cell.RoomIngress;
import bzn.cell.RoundRoomRoutes;
import bzn.cell.RoundWallet;
import bzn.cell.WalletBalanceRoutes;
import bzn.cell.WalletCommandClient;
import bzn.cell.WalletCommandRoutes;
import bzn.cell.WalletOwnerRoutes;
import bzn.cluster.node.NodeAgent;
import bzn.cluster.node.Rendezvous;
import bzn.cluster.room.BetIntent;
import bzn.cluster.room.BetRoomCodec;
import bzn.cluster.room.ExcludeDecision;
import bzn.cluster.room.HoldOutcome;
import bzn.cluster.room.InstantRules;
import bzn.cluster.room.Journaled;
import bzn.cluster.room.SpinIntent;
import bzn.cluster.room.SpinOutcome;
import bzn.cluster.room.RoomHost;
import bzn.core.id.Uuid7;
import bzn.core.time.Clock;
import bzn.games.CounterFixture;
import bzn.cell.HostedRooms;
import bzn.games.DuelFixture;
import bzn.journal.JdbcJournalStore;
import bzn.journal.JournalSchema;
import bzn.runtime.RuntimeNode;
import bzn.runtime.WalletPort;
import bzn.wallet.WalletSchema;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import bzn.wallet.pg.PgWalletService;
import bzn.wallet.pg.WalletJournal;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.nats.client.Connection;
import io.nats.client.api.StorageType;
import io.nats.client.api.StreamConfiguration;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.postgresql.ds.PGSimpleDataSource;

/** Dữ liệu và điều khiển dành cho thử nghiệm cục bộ với ví, journal và runtime phòng thật. */
final class RoundFixture implements AutoCloseable {

    private static final String A = "round-a";
    private static final String B = "round-b";
    private static final String BALANCES = "ROUND_BALANCES";
    private static final String WALLET_NODE = "round-wallet";
    private static final long GAME = 1;
    private static final long PLAYER = 21;
    private static final int VIN = 1;
    private static final int XU = 2;

    private final long room = LongStream.rangeClosed(1, 64)
            .filter(id -> B.equals(Rendezvous.winner(id, List.of(A, B)))).findFirst().orElseThrow();
    private final ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
    private final AtomicReference<CompletableFuture<Void>> blockedHold = new AtomicReference<>();
    private final Clock clock = Clock.system();
    private HikariDataSource walletDs;
    private HikariDataSource auditDs;
    private HikariDataSource leaseDs;
    private JdbcJournalStore journal;
    private PgWalletService wallet;
    private WalletJournal walletJournal;
    private volatile boolean following;
    private FutureTask<Void> follower;
    private RuntimeNode a;
    private RuntimeNode b;
    private static final long FIRST_LOAD_ROOM = 10_000;
    private final List<Long> loadIds = new ArrayList<>();
    private final List<MatchLoop> loops = new ArrayList<>();
    volatile boolean clocksEnabled = true;
    private final List<RoomIngress> loadRoutes = new ArrayList<>();
    private RoundRoomRoutes roomRoutes;
    private RoundRoomRoutes counterRoutes;
    private RoundRoomRoutes instantRoutes;
    private LobbyRoutes lobbyRoutes;
    private JackpotPublisher jackpots;
    private RoundRoomRoutes tableRoutes;
    private DuelTable duel;
    private WalletCommandClient walletClient;
    private HikariDataSource journalDs;
    private EscrowRoutes escrow;
    private AutoCloseable transfers;
    private WalletBalanceRoutes balanceRoutes;
    private WalletCommandRoutes walletCommands;
    private WalletOwnerRoutes walletDirectory;

    void start(Connection nats, String jdbcUrl, String user, String password, boolean withJournal, int players,
               int rooms, int lanes, int nodes)
            throws Exception {
        journalDs = dataSource(jdbcUrl, user, password, null, "round-rooms", rooms > 0 ? 12 * nodes : 20);
        try (var c = journalDs.getConnection(); var sql = c.createStatement()) {
            sql.execute("CREATE DATABASE round_wallet");
        }
        JournalSchema.migrate(journalDs);
        if (rooms > 0) {
            leaseDs = dataSource(jdbcUrl, user, password, null, "round-lease", nodes);
            journal = new JdbcJournalStore(journalDs, Map.of(), leaseDs);
        } else {
            journal = new JdbcJournalStore(journalDs);
        }
        journal.createRoom(room);
        journal.createRoom(room + 100);
        journal.createRoom(room + 200);
        journal.createRoom(room + 300);
        if (rooms > 0) {
            try (var c = journalDs.getConnection(); var sql = c.prepareStatement("""
                    INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms)
                    VALUES(?,'test-instant',1,'instant',1,0)
                    """)) {
                for (long id = FIRST_LOAD_ROOM; id < FIRST_LOAD_ROOM + rooms; id++) {
                    journal.createRoom(id);
                    loadIds.add(id);
                    sql.setLong(1, id);
                    sql.addBatch();
                }
                sql.executeBatch();
            }
        }
        try (var c = journalDs.getConnection(); var sql = c.prepareStatement("""
                INSERT INTO room_module(room_id, module_id, rules_version, archetype, game_id, betting_ms)
                VALUES (?, 'manual', 1, 'manual', 1, 0), (?, 'test-counter', 1, 'state', 0, 0),
                       (?, 'test-instant', 1, 'instant', 1, 0), (?, 'test-duel', 1, 'state', 0, 0)
                """)) {
            sql.setLong(1, room);
            sql.setLong(2, room + 100);
            sql.setLong(3, room + 200);
            sql.setLong(4, room + 300);
            sql.executeUpdate();
        }
        try (var c = journalDs.getConnection(); var seats = c.prepareStatement(
                "INSERT INTO room_seating(room_id,capacity,hold_ms) VALUES(?,2,15000)")) {
            // Quyền thử nghiệm chỉ có trong môi trường RoundFixture.
            try (var mods = c.createStatement()) {
                mods.execute("INSERT INTO chat_moderator SELECT room_id,21 FROM room_module UNION ALL SELECT 0,21");
            }
            seats.setLong(1, room + 100);
            seats.executeUpdate();
            seats.setLong(1, room + 300);
            seats.executeUpdate();
            try (var cfg = c.prepareStatement(
                    "INSERT INTO duel_table(room_id,currency,buy_in,stake,fee,move_ms) VALUES(?,1,20,10,1,4000)")) {
                cfg.setLong(1, room + 300);
                cfg.executeUpdate();
            }
        }
        var matches = new java.util.HashMap<Long, HostedRooms.Binding>();
        matches.put(room + 100, new HostedRooms.Binding("test-counter", null, new CounterMatch()));
        var clocks = ClockFixture.create(journalDs, journal, matches);
        lobbyRoutes = "1".equals(System.getenv("BZN_TEST_VOICE_RELAY")) || "1".equals(System.getenv("BZN_VOICE_SOCKET"))
                ? new LobbyRoutes(nats, journalDs, clock, matches)
                : LobbyRoutes.localFixture(nats, journalDs, clock, matches);
        walletDs = dataSource(jdbcUrl, user, password, "round_wallet", "round-wallet", 20);
        WalletSchema.migrate(walletDs);
        seedWallet(players);
        if (withJournal) {
            // Kiểm toàn sổ có thể lâu hơn giới hạn 3 giây của kết nối giao dịch.
            // Chỉ cấp nhóm đọc riêng cho bài bền. Giữ nguyên thời hạn trên đường ghi.
            if (soak()) auditDs = dataSource(jdbcUrl, user, password, "round_wallet", "round-audit", 2, 900);
            walletJournal = new WalletJournal(walletDs);
            walletJournal.enable();
            following = true;
            follower = new FutureTask<>(() -> {
                walletJournal.follow(() -> following);
                return null;
            });
            Thread.startVirtualThread(follower);
        }

        nats.jetStreamManagement().addStream(StreamConfiguration.builder().name(BALANCES)
                .subjects("user.*.out").storageType(StorageType.File).maxAge(Duration.ofMinutes(10)).build());
        // 0 xử lý tài khoản trung chuyển 1024 khi nạp và rút tiền ở bàn.
        int[] partitions = IntStream.concat(IntStream.of(AccountIds.partition(GAME), 0, AccountIds.partition(room + 300)),
                LongStream.range(PLAYER, PLAYER + players).mapToInt(AccountIds::partition)).distinct().toArray();
        var walletConfig = PgWalletService.Config.defaults(WALLET_NODE).withLanes(lanes).withPartitions(partitions);
        wallet = new PgWalletService(walletDs, walletConfig, clock,
                WalletBalanceRoutes.publisher(nats.jetStream(), BALANCES));
        wallet.start();
        walletCommands = new WalletCommandRoutes(nats, "local", WALLET_NODE, wallet);
        walletDirectory = new WalletOwnerRoutes(nats, "local", walletDs);
        walletClient = new WalletCommandClient(nats, "local", Duration.ofSeconds(3));
        var walletPort = new RoundWallet(walletClient, GAME,
                bet -> Uuid7.timestampMillis(bet.transferId()) + Duration.ofDays(1).toMillis());
        a = node(A, pauseHoldResult(walletPort));
        b = node(B, walletPort);
        roomRoutes = new RoundRoomRoutes(nats, journal, room, Map.of(A, a, B, b));
        counterRoutes = new RoundRoomRoutes(nats, journal, room + 100, Map.of(A, a, B, b));
        instantRoutes = new RoundRoomRoutes(nats, journal, room + 200, Map.of(A, a, B, b));
        tableRoutes = new RoundRoomRoutes(nats, journal, room + 300, Map.of(A, a, B, b));
        if (!clocks.isEmpty()) {
            for (var runtime : nodes == 2 ? List.of(a, b) : List.of(a)) {
                var loop = new MatchLoop(journalDs, nats, matches, runtime.node(), () -> clocksEnabled, clock);
                loops.add(loop);
                loadRoutes.add(new RoomIngress(nats, journal, clocks, runtime, () -> true, loop));
            }
        }
        if (!loadIds.isEmpty()) {
            loadRoutes.add(new RoomIngress(nats, journal, loadIds, a, () -> true));
            if (nodes == 2) loadRoutes.add(new RoomIngress(nats, journal, loadIds, b, () -> true));
        }
        escrow = new EscrowRoutes(nats, "local", WALLET_NODE, wallet);
        var recovery = new bzn.wallet.pg.WalletTransfers(wallet).startRecovery();
        transfers = recovery::close;
        duel = new DuelTable(journalDs, walletClient, Map.of(room + 300,
                new DuelTable.Binding("test-duel", null, new DuelFixture())));
        balanceRoutes = new WalletBalanceRoutes(nats, wallet);
        jackpots = new JackpotPublisher(nats, "local", walletDs);
        nats.flush(Duration.ofSeconds(5));
        a.start();
        if (nodes == 2) {
            b.start();
            for (long id : loadIds) awaitServing(B.equals(Rendezvous.winner(id, List.of(A, B))) ? b : a, id);
        } else {
            awaitRoom(a, 1, true);
            for (long id : new long[] {room + 100, room + 200, room + 300}) awaitServing(a, id);
            for (long id : loadIds) awaitServing(a, id);
        }
        for (long id : clocks) {
            awaitServing(nodes == 2 && B.equals(Rendezvous.winner(id, List.of(A, B))) ? b : a, id);
        }
    }

    private void awaitServing(RuntimeNode node, long id) throws Exception {
        long deadline = clock.nanos() + Duration.ofSeconds(15).toNanos();
        do {
            var handle = node.route(id).get(3, TimeUnit.SECONDS);
            if (handle.isPresent()) {
                var ready = new CompletableFuture<Boolean>();
                handle.get().submit(host -> ready.complete(host.phase() == RoomHost.Phase.SERVING));
                if (ready.get(3, TimeUnit.SECONDS)) return;
            }
            Thread.sleep(25);
        } while (clock.nanos() < deadline);
        throw new IllegalStateException("Phòng chưa phục vụ " + id);
    }

    long roomId() {
        return room;
    }

    /** Dùng lại bộ đếm để thử quyền xem và ghi điểm khi chạm ngưỡng. */
    private static final class CounterMatch implements bzn.cluster.room.StateRules.Scored,
            bzn.cluster.room.StateRules.PlayerView, bzn.cluster.room.StateRules.TeamRoster {
        private final CounterFixture counter = new CounterFixture();
        @Override public byte[] initialState() { return counter.initialState(); }
        @Override public byte[] view(byte[] state) { return counter.view(state); }
        @Override public Transition apply(byte[] state, long user, int command, byte[] input) {
            return counter.apply(state, user, command, input);
        }

        @Override
        public boolean finished(byte[] state) {
            return java.nio.ByteBuffer.wrap(state).getLong() >= 127;
        }

        @Override
        public java.util.Map<Long, Integer> scores(byte[] state, java.util.List<Long> players) {
            var points = new java.util.HashMap<Long, Integer>();
            int score = java.nio.ByteBuffer.wrap(state).getInt(4);
            for (long player : players) points.put(player, score);
            if (score == 128) points.put(players.getFirst(), score + 1);
            return points;
        }

        @Override
        public java.util.Map<Long, Integer> teams(byte[] state, java.util.List<Long> players, int count) {
            // Đánh số ngược để phân biệt quyền do bộ luật cấp với cách mặc định theo ghế.
            var result = new java.util.HashMap<Long, Integer>();
            for (int i = 0; i < players.size(); i++) result.put(players.get(i), count - i % count);
            return result;
        }

        @Override
        public byte[] forPlayer(byte[] state, long authenticatedUser) {
            return java.nio.ByteBuffer.allocate(Long.BYTES).putLong(authenticatedUser).array();
        }
    }

    void teams(boolean enabled) throws Exception {
        try (var c = journalDs.getConnection();
                var team = c.prepareStatement("SELECT bzn_competition_settings(?,?,7)");
                var seats = c.prepareStatement("UPDATE room_seating SET capacity=? WHERE room_id=?")) {
            c.setAutoCommit(false);
            seats.setInt(1, enabled ? 4 : 2);
            seats.setLong(2, room + 100);
            seats.executeUpdate();
            team.setLong(1, room + 100);
            team.setInt(2, enabled ? 2 : 0);
            team.execute();
            c.commit();
        }
    }

    void startSeason() throws Exception {
        try (var c = journalDs.getConnection(); var q = c.prepareStatement("""
                UPDATE hosted_room SET season='S1' WHERE room_id=? AND host_id IS NULL AND NOT active
                """)) {
            q.setLong(1, room + 100);
            if (q.executeUpdate() != 1) throw new IllegalStateException("room occupied");
        }
    }

    void enableHosted() throws Exception {
        try (var c = journalDs.getConnection(); var cfg = c.createStatement();
                var enable = c.prepareStatement("SELECT bzn_enable_hosted(?,300)")) {
            cfg.executeUpdate("UPDATE duel_table SET move_ms=30000");
            for (long id : new long[] {room + 100, room + 300}) {
                enable.setLong(1, id);
                enable.execute();
            }
        }
    }

    void idle(long id, long user) throws Exception {
        try (var c = journalDs.getConnection(); var expire = c.prepareStatement("""
                UPDATE hosted_member SET idle_until=clock_timestamp()-interval '1 second'
                 WHERE room_id=? AND user_id=?
                """)) {
            expire.setLong(1, id);
            expire.setLong(2, user);
            if (expire.executeUpdate() != 1) throw new IllegalStateException("membership");
        }
    }

    synchronized void pauseTable() {
        duel.close();
    }

    synchronized void recoverTable() {
        duel.close();
        duel = new DuelTable(journalDs, walletClient, Map.of(room + 300,
                new DuelTable.Binding("test-duel", null, new DuelFixture())));
    }

    /** Chỉ dùng trong tiến trình thử. Đợi các tác vụ nền xả xong rồi dựng lại từ ảnh trước tải. */
    String walletAudit() throws Exception {
        long started = System.nanoTime();
        long deadline = started + Duration.ofSeconds(soak() ? 900 : 15).toNanos();
        var source = auditDs == null ? walletDs : auditDs;
        var verifier = auditDs == null ? walletJournal : new WalletJournal(auditDs);
        try (var c = source.getConnection(); var sql = c.createStatement()) {
            while (true) {
                try (var r = sql.executeQuery("""
                        SELECT EXISTS (SELECT FROM aggregate_pending)
                            OR EXISTS (SELECT FROM outbox WHERE published_at IS NULL)
                            OR EXISTS (SELECT FROM wallet_transfer WHERE stage IN ('REQUESTED','IN_TRANSIT'))
                        """)) {
                    r.next();
                    if (!r.getBoolean(1)) break;
                }
                if (System.nanoTime() >= deadline) throw new IllegalStateException("Ví chưa xả hết lệnh");
                Thread.sleep(50);
            }
            long online = 0;
            if (follower != null) {
                while (walletJournal.progress().backlog() > 0 && !follower.isDone()) {
                    if (System.nanoTime() >= deadline) throw new IllegalStateException("Đối chiếu trực tuyến chưa kịp");
                    Thread.sleep(25);
                }
                following = false;
                follower.get(3, TimeUnit.SECONDS);
                online = verifier.audit().progress().projected();
            }
            long drain = (System.nanoTime() - started) / 1_000_000;
            long elapsed = 0;
            long rows = 0;
            long batches = 0;
            long backlog = 0;
            if (walletJournal != null) {
                long start = System.nanoTime();
                verifier.rewind();
                while (verifier.project(128) == 128) {
                    if (System.nanoTime() >= deadline) throw new IllegalStateException("Phát lại quá hạn");
                }
                elapsed = (System.nanoTime() - start) / 1_000_000;
                var report = verifier.audit();
                rows = report.rows();
                batches = report.progress().recorded();
                backlog = report.progress().backlog();
            }
            try (var r = sql.executeQuery("""
                    SELECT (SELECT count(*) FROM action_registry),
                        (SELECT count(*) FROM tx_registry WHERE kind=4 AND state=7),
                        (SELECT count(*) FROM tx_registry WHERE state IN (1,4)),
                        (SELECT count(*) FROM ledger_entry),
                        (SELECT coalesce(sum(available),0) FROM account WHERE kind=3 AND currency=1),
                        (SELECT coalesce(sum(available),0) FROM account WHERE kind=1 AND currency=1),
                        (SELECT coalesce(sum(held),0) FROM account WHERE kind=1),
                        bzn_log_unbalanced(),(SELECT coalesce(sum(pg_column_size(changes)),0) FROM wallet_log_batch)
                    """)) {
                r.next();
                return """
                        {"actions":%d,"spins":%d,"unfinishedOrRefused":%d,"entries":%d,"pot":%d,"players":%d,
                         "held":%d,"unbalanced":%b,"bytes":%d,"errors":%d,"replayMs":%d,"rows":%d,
                         "batches":%d,"backlog":%d,"online":%d,"drainMs":%d}
                        """.formatted(r.getLong(1), r.getLong(2), r.getLong(3), r.getLong(4), r.getLong(5),
                        r.getLong(6), r.getLong(7), r.getBoolean(8), r.getLong(9), failures.size(), elapsed,
                        rows, batches, backlog, online, drain);
            }
        }
    }

    // Chỉ đo trên cụm giả lập, sau mỗi cửa sổ. Không trả danh tính, từ đã chơi hoặc dữ liệu riêng.
    String soakRoom(long roomId) throws Exception {
        if (!soak() || walletJournal == null) throw new IllegalStateException("Cần phiên đo bền");
        try (var c = journalDs.getConnection(); var q = c.prepareStatement("""
                SELECT h.host_id IS NULL AND NOT h.active,
                    (SELECT count(*) FROM hosted_member WHERE room_id=h.room_id AND role IN ('PLAYER','OBSERVER')),
                    (SELECT count(*) FROM lobby_seat WHERE room_id=h.room_id AND released_ms IS NULL),
                    (SELECT count(*) FROM hosted_action WHERE room_id=h.room_id AND match_no=h.last_match)
                FROM hosted_room h WHERE h.room_id=?
                """)) {
            q.setLong(1, roomId);
            try (var r = q.executeQuery()) {
                if (!r.next()) throw new IllegalArgumentException("Thiếu phòng thử");
                var heap = java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
                return """
                        {"empty":%b,"members":%d,"seats":%d,"actions":%d,"heapBytes":%d,"walletBacklog":%d}
                        """.formatted(r.getBoolean(1), r.getLong(2), r.getLong(3), r.getLong(4),
                        heap.getUsed(), walletJournal.progress().backlog());
            }
        }
    }

    String traffic() throws Exception {
        var metrics = wallet.metrics();
        try (var c = journalDs.getConnection(); var s = c.createStatement();
             var r = s.executeQuery("""
                    SELECT count(*),coalesce(sum(intents),0),coalesce(sum(resolved),0),
                           count(*) FILTER (WHERE intents<>resolved OR resolved=0 OR n<>hi-lo+1),
                           coalesce(min(intents),0),coalesce(max(intents),0),
                           (SELECT count(DISTINCT owner_node) FROM room_head WHERE room_id>=10000)
                    FROM (SELECT room_id,count(*) FILTER (WHERE kind=13) intents,
                          count(*) FILTER (WHERE kind=14) resolved,
                          count(DISTINCT seq) n,min(seq) lo,max(seq) hi
                          FROM room_journal WHERE room_id>=10000 GROUP BY room_id) t
                    """)) {
            r.next();
            return """
                    {"rooms":%d,"intents":%d,"resolved":%d,"broken":%d,"min":%d,"max":%d,
                     "submitted":%d,"finished":%d,"overloaded":%d,"walletBatches":%d,"fallbacks":%d,
                     "pageRequests":%d,"pageQueries":%d,"accessRequests":%d,"accessQueries":%d,"rejected":%d,
                     "owners":%d,"forwarded":%d,"roomErrors":%d}
                    """.formatted(r.getLong(1), r.getLong(2), r.getLong(3), r.getLong(4), r.getLong(5), r.getLong(6),
                    metrics.submitted(), metrics.finished(), metrics.overloaded(), metrics.batches(), metrics.batchFallbacks(),
                    lobbyRoutes.pageRequests(), lobbyRoutes.pageQueries(),
                    loadRoutes.stream().mapToLong(RoomIngress::requests).sum(),
                    loadRoutes.stream().mapToLong(RoomIngress::queries).sum(),
                    loadRoutes.stream().mapToLong(RoomIngress::rejected).sum(), r.getLong(7),
                    loadRoutes.stream().mapToLong(RoomIngress::forwarded).sum(), failures.size());
        }
    }

    String tableLedger() throws Exception {
        try (var c = walletDs.getConnection(); var sql = c.prepareStatement("""
                SELECT count(*),coalesce(sum(fee),0),
                    (SELECT count(*) FROM wallet_transfer_audit WHERE clearing<>in_transit),
                    (SELECT count(*) FROM wallet_transfer WHERE stage IN ('IN_TRANSIT','REQUESTED')),
                    (SELECT count(*) FROM (SELECT tx_id FROM ledger_entry GROUP BY tx_id HAVING sum(amount)<>0) bad),
                    (SELECT coalesce(sum(available),0) FROM account WHERE kind=8)
                FROM wallet_table_round WHERE table_id=?
                """)) {
            sql.setLong(1, room + 300);
            try (var result = sql.executeQuery()) {
                result.next();
                return """
                        {"hands":%d,"fees":%d,"discrepancies":%d,"pending":%d,"imbalances":%d,"escrow":%d}
                        """.formatted(result.getLong(1), result.getLong(2), result.getLong(3), result.getLong(4),
                        result.getLong(5), result.getLong(6));
            }
        }
    }

    void pauseNextHold() {
        if (!blockedHold.compareAndSet(null, new CompletableFuture<>())) {
            throw new IllegalStateException("hold already paused");
        }
    }

    private void releaseHold() {
        var gate = blockedHold.getAndSet(null);
        if (gate != null) {
            gate.complete(null);
        }
    }

    /** Dừng nút đang sở hữu, không giải phóng trước quyền ghi hoặc sửa hạn trong kho. */
    void loseClockOwner(long id) throws Exception {
        if (loops.size() != 2 || id < 5000 || id > 5064) throw new IllegalStateException();
        var prior = journal.head(id).orElseThrow();
        int index = A.equals(prior.ownerNode()) ? 0 : 1;
        var survivor = index == 0 ? b : a;
        loadRoutes.remove(index).close();
        loops.remove(index).close();
        if (index == 0) {
            a.close();
            a = null;
        } else {
            b.close();
            b = null;
        }
        awaitServing(survivor, id);
        var next = journal.head(id).orElseThrow();
        if (next.ownerEpoch() <= prior.ownerEpoch() || !survivor.node().equals(next.ownerNode())) {
            throw new IllegalStateException("Chưa đổi chủ");
        }
    }

    void suspendClockPlayer() throws Exception {
        try (var c = journalDs.getConnection(); var q = c.createStatement()) {
            q.execute("SELECT bzn_control_player(22,'SUSPEND','Thử thu hồi quyền điều khiển')");
        }
    }

    void handoff() throws Exception {
        releaseHold();
        awaitRoom(a, 1, true);
        advance(a);
        awaitRoom(a, 1, false);
        b.start();
        awaitRoom(b, 1, false);
        advance(b);
        awaitRoom(b, 2, true);
    }

    String ledger() throws Exception {
        var entries = journal.readAfter(room, 0);
        long intents = entries.stream().filter(e -> e.kind() == BetRoomCodec.BET_INTENT).count();
        long confirmed = entries.stream().filter(e -> e.kind() == BetRoomCodec.BET_HELD).count();
        try (var c = walletDs.getConnection(); var read = c.prepareStatement(
                "SELECT count(*), coalesce(sum(amount), 0), coalesce(json_agg(tx_id ORDER BY tx_id), '[]') "
                        + "FROM tx_registry WHERE kind = 1 AND state = ? "
                        + "AND debit_account IN (?, ?)")) {
            read.setInt(1, TxState.PENDING.code());
            read.setObject(2, AccountIds.player(PLAYER, VIN));
            read.setObject(3, AccountIds.player(PLAYER, XU));
            try (var rs = read.executeQuery()) {
                rs.next();
                var head = journal.head(room).orElseThrow();
                return """
                        {"intents":%d,"confirmed":%d,"holds":%d,"held":%d,"transfers":%s,"ownerEpoch":%d,"errors":%d}
                        """.formatted(intents, confirmed, rs.getLong(1), rs.getLong(2), rs.getString(3),
                        head.ownerEpoch(), failures.size());
            }
        }
    }

    private static boolean soak() {
        return Boolean.getBoolean("bzn.test.soak");
    }

    private void seedWallet(int players) throws Exception {
        try (var c = walletDs.getConnection();
             var aggregate = c.prepareStatement("SELECT bzn_wallet_open_aggregate(?, ?, ?, ?)");
             var player = c.prepareStatement("SELECT bzn_wallet_open_players(?, ?, ?, ?, ?)")) {
            for (int currency : new int[] {VIN, XU}) {
                aggregate.setLong(2, GAME);
                aggregate.setInt(3, currency);
                aggregate.setBoolean(4, true);
                aggregate.setInt(1, AccountIds.HOUSE);
                aggregate.execute();
                aggregate.setBoolean(4, false);
                aggregate.setInt(1, AccountIds.JACKPOT);
                aggregate.execute();
                aggregate.setBoolean(4, true);
                aggregate.setInt(1, AccountIds.EXTERNAL);
                aggregate.execute();
                player.setLong(1, PLAYER);
                player.setLong(2, PLAYER + players - 1);
                player.setInt(3, currency);
                player.setLong(4, currency == VIN ? (soak() ? 100_000 : 1_000) : 80);
                player.setObject(5, AccountIds.external(GAME, currency));
                player.execute();
            }
        }
    }

    private static HikariDataSource dataSource(String jdbcUrl, String user, String password, String database,
                                               String name, int capacity) {
        return dataSource(jdbcUrl, user, password, database, name, capacity, 3);
    }

    private static HikariDataSource dataSource(String jdbcUrl, String user, String password, String database,
                                               String name, int capacity, int socketTimeout) {
        var ds = new PGSimpleDataSource();
        ds.setURL(jdbcUrl);
        ds.setUser(user);
        ds.setPassword(password);
        ds.setConnectTimeout(3);
        ds.setSocketTimeout(socketTimeout);
        if (database != null) ds.setDatabaseName(database);
        var config = new HikariConfig();
        config.setDataSource(ds);
        config.setMinimumIdle(0);
        config.setMaximumPoolSize(capacity);
        config.setPoolName(name);
        config.setConnectionTimeout(3_000);
        return new HikariDataSource(config);
    }

    private static final class InstantExample implements InstantRules {
        @Override public boolean accepts(long amount) { return amount == 10; }
        @Override public Draw draw(int currency, long amount) { throw new IllegalArgumentException(); }
        @Override public boolean accepts(int currency, long amount, byte[] parameters) {
            return accepts(amount) && parameters.length == 1 && parameters[0] >= 0 && parameters[0] < 4;
        }
        @Override public Draw draw(int currency, long amount, byte[] parameters) {
            return new Draw(List.of((int) parameters[0]), parameters[0], 1, false);
        }
    }

    private RuntimeNode node(String name, WalletPort port) {
        return new RuntimeNode(new NodeAgent.Config(name, 8_000, 150), "round-cell", journal,
                id -> new RuntimeNode.RoomConfig(id == room ? null
                        : id == room + 200 || id >= FIRST_LOAD_ROOM ? new InstantExample() : id == room + 300 ? new DuelFixture() : new CounterFixture(), port, host -> { }),
                RoundRoomRoutes::reply, (node, room, phase) -> { }, failures::add, () -> true);
    }

    private WalletPort pauseHoldResult(WalletPort delegate) {
        return new WalletPort() {
            @Override
            public HoldOutcome hold(Journaled<BetIntent> intent) {
                HoldOutcome outcome = delegate.hold(intent);
                var gate = blockedHold.get();
                if (gate != null && outcome == HoldOutcome.HELD) {
                    gate.orTimeout(20, TimeUnit.SECONDS).join();
                }
                return outcome;
            }

            @Override
            public SpinOutcome spin(Journaled<SpinIntent> intent) {
                return delegate.spin(intent);
            }

            @Override
            public boolean cancel(Journaled<ExcludeDecision> decision) {
                return delegate.cancel(decision);
            }
        };
    }

    private void advance(RuntimeNode node) throws Exception {
        var advanced = new CompletableFuture<RoomHost.Reply>();
        node.route(room).get(3, TimeUnit.SECONDS).orElseThrow()
                .submit(host -> host.advanceRound((RoundRoomRoutes.ReplyTo) advanced::complete));
        if (((RoomHost.RoundReply) advanced.get(3, TimeUnit.SECONDS)).moved()) {
            throw new IllegalStateException("round owner moved");
        }
    }

    private void awaitRoom(RuntimeNode node, long round, boolean open) throws Exception {
        long deadline = clock.nanos() + Duration.ofSeconds(12).toNanos();
        do {
            var handle = node.route(room).get(3, TimeUnit.SECONDS);
            if (handle.isPresent()) {
                var ready = new CompletableFuture<Boolean>();
                handle.get().submit(host -> ready.complete(host.phase() == RoomHost.Phase.SERVING
                        && host.ledger().round() == round && host.ledger().open() == open
                        && !host.ledger().hasUnresolved()));
                if (ready.get(3, TimeUnit.SECONDS)) {
                    return;
                }
            }
            Thread.sleep(25);
        } while (clock.nanos() < deadline);
        throw new IllegalStateException("room not ready on " + node.node() + " in round " + round);
    }

    @Override
    @SuppressWarnings("try")
    public void close() {
        following = false;
        if (follower != null) follower.cancel(true);
        releaseHold();
        for (var route : loadRoutes.reversed()) {
            try { route.close(); } catch (Exception e) { failures.add(e); }
        }
        for (var loop : loops) loop.close();
        // Đóng theo thứ tự ngược lúc dựng, kể cả khi bước dựng giữa chừng thất bại.
        try (var roomDb = journalDs; var leaseDb = leaseDs; var moneyDb = walletDs; var auditDb = auditDs;
             var service = wallet; var nodeA = a; var nodeB = b;
             var commands = walletCommands; var directory = walletDirectory;
             var rooms = roomRoutes; var extra = counterRoutes; var instant = instantRoutes; var lobby = lobbyRoutes; var balances = balanceRoutes; var pots = jackpots;
             var tables = tableRoutes; var routes = escrow; var runner = transfers; var coordinator = duel) {
            // Các tài nguyên tự đóng ở cuối khối.
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
