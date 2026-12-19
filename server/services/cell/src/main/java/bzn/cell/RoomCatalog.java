package bzn.cell;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.GameRules;
import bzn.cluster.room.InstantRules;
import bzn.cluster.room.RoomHost;
import bzn.cluster.room.RoundRules;
import bzn.cluster.room.StateRules;
import bzn.cluster.room.TableRules;
import bzn.core.id.Uuid7;
import bzn.core.id.Uuid7Generator;
import bzn.runtime.RuntimeNode;
import bzn.wallet.api.WalletCommands;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;

/** Cấu hình cố định trong một lần chạy. Chỉ tạo luật cho module có phòng được gán tường minh. */
final class RoomCatalog {
    private static final String MANUAL = "manual";
    private static final String PREFIX = "BZN_ROOM_";
    private final Map<Long, Binding> bindings = new TreeMap<>();

    private final Uuid7Generator ids = Uuid7Generator.system();
    private Map<Long, UUID> verified = Map.of();

    record Binding(String module, long game, GameRules rules, String sha) {
        String scope() {
            return rules instanceof StateRules.PlayerView ? "player" : "public";
        }

        String type() {
            return switch (rules) {
                case null -> MANUAL;
                case RoundRules r -> "round";
                case InstantRules r -> "instant";
                case StateRules r -> "state";
            };
        }

        int version() {
            return rules == null ? 1 : rules.version();
        }

        long bettingMillis() {
            return rules instanceof RoundRules round ? round.bettingMillis() : 0;
        }

        RuntimeNode.RoomConfig config(WalletCommands commands, Consumer<RoomHost> events) {
            if (rules instanceof StateRules) {
                return new RuntimeNode.RoomConfig(rules, null, events);
            }
            var wallet = new RoundWallet(commands, game, bet -> {
                if (bet.betClosesAt() > 0) {
                    return Math.addExact(bet.betClosesAt(), Duration.ofDays(1).plusSeconds(5).toMillis());
                }
                return Math.addExact(Uuid7.timestampMillis(bet.transferId()), Duration.ofDays(1).toMillis());
            });
            return new RuntimeNode.RoomConfig(rules, wallet, events);
        }
    }

    static RoomCatalog load(Map<String, String> env) {
        var providers = ServiceLoader.load(GameModule.class).stream().toList();
        var hashes = new HashMap<Class<? extends GameModule>, String>();
        providers.forEach(p -> hashes.computeIfAbsent(p.type(), RulePackage::inspect));
        return new RoomCatalog(env, providers.stream().map(ServiceLoader.Provider::get).toList(), hashes);
    }

    RoomCatalog(Map<String, String> env, Iterable<GameModule> modules) {
        this(env, modules, new HashMap<>());
    }

    private RoomCatalog(Map<String, String> env, Iterable<GameModule> modules,
                        Map<Class<? extends GameModule>, String> hashes) {
        var registry = new HashMap<String, GameModule>();
        for (var module : modules) {
            String id = module.id();
            if (!id.matches("[a-z][a-z0-9-]{0,62}") || MANUAL.equals(id) || registry.putIfAbsent(id, module) != null) {
                throw new IllegalArgumentException("Tên module không hợp lệ hoặc bị trùng: " + id);
            }
        }
        String explicit = env.get(PREFIX + "BINDINGS");
        if (explicit != null && env.containsKey(PREFIX + "IDS")) {
            throw new IllegalArgumentException("Cấu hình đồng thời BZN_ROOM_IDS và BZN_ROOM_BINDINGS");
        }
        String entries = explicit == null ? legacyBindings(env) : explicit;
        var expected = RulePins.parse(env.get(PREFIX + "RULE_PINS"));
        var random = new SecureRandom();
        for (String item : entries.split(",", -1)) {
            String[] fields = item.strip().split(":", -1);
            if (fields.length != 3) {
                throw new IllegalArgumentException("Mỗi phòng cần roomId:module:gameId");
            }
            long room = Long.parseLong(fields[0]);
            String id = fields[1];
            long game = Long.parseLong(fields[2]);
            if (room <= 0 || bindings.containsKey(room)) {
                throw new IllegalArgumentException("Mã phòng không hợp lệ hoặc bị trùng: " + room);
            }
            GameRules rules = null;
            String sha = RulePackage.manual();
            if (!MANUAL.equals(id)) {
                var module = registry.get(id);
                if (module == null) {
                    throw new IllegalArgumentException("Thiếu module cho phòng " + room + ": " + id);
                }
                sha = hashes.computeIfAbsent(module.getClass(), RulePackage::inspect);
                expected.checkPackage(id, sha);
                String setting = PREFIX + id.toUpperCase(Locale.ROOT).replace('-', '_') + "_BET_MS";
                long duration = Long.parseLong(env.getOrDefault(setting, "12000"));
                rules = Objects.requireNonNull(module.create(new GameModule.Context(room, random::nextInt, duration)));
                expected.checkVersion(id, rules.version());
                if (rules instanceof StateRules.HostStart policy
                        && (policy.minimumPlayers() < 2 || policy.minimumPlayers() > 256)) {
                    throw new IllegalArgumentException("Số người tối thiểu không hợp lệ cho phòng " + room);
                }
            }
            if (rules != null && !Objects.equals(rules.getClass().getProtectionDomain().getCodeSource(),
                    registry.get(id).getClass().getProtectionDomain().getCodeSource())) {
                throw new IllegalArgumentException("Luật và bộ cung cấp phải nằm trong cùng gói");
            }
            Binding binding = new Binding(id, game, rules, sha);
            if ((rules instanceof StateRules ? game != 0 : game <= 0) || binding.version() <= 0
                    || rules instanceof RoundRules && binding.bettingMillis() <= 0) {
                throw new IllegalArgumentException("Thông số module không hợp lệ cho phòng " + room);
            }
            bindings.put(room, binding);
        }
        expected.checkUsed();
    }

    /** Đọc cấu hình lab đời đầu, kể cả khi module được yêu cầu bị thiếu trong classpath. */
    private static String legacyBindings(Map<String, String> env) {
        String ids = env.get(PREFIX + "IDS");
        if (ids == null) {
            throw new IllegalArgumentException("Thiếu BZN_ROOM_BINDINGS hoặc BZN_ROOM_IDS");
        }
        var rooms = new TreeMap<Long, String>();
        for (String entry : ids.split(",", -1)) {
            long room = Long.parseLong(entry.strip());
            rooms.put(room, room + ":manual:" + env.getOrDefault(PREFIX + "GAME", "1"));
        }
        var assigned = new HashSet<Long>();
        for (var entry : env.entrySet()) {
            String name = entry.getKey();
            if (!name.matches("BZN_ROOM_[A-Z][A-Z0-9_]*_ID") || "0".equals(entry.getValue())) {
                continue;
            }
            long room = Long.parseLong(entry.getValue());
            if (!rooms.containsKey(room) || !assigned.add(room)) {
                throw new IllegalArgumentException("Phòng ngoài danh sách hoặc gán nhiều module: " + room);
            }
            String id = name.substring(PREFIX.length(), name.length() - 3).toLowerCase(Locale.ROOT).replace('_', '-');
            rooms.put(room, room + ":" + id + ":" + room);
        }
        return String.join(",", rooms.values());
    }

    Set<Long> rooms() {
        return Set.copyOf(bindings.keySet());
    }

    Map<Long, UUID> pins() {
        if (!verified.keySet().equals(bindings.keySet())) {
            throw new IllegalStateException("Chưa xác minh đủ gói luật");
        }
        return verified;
    }

    boolean usesWallet() {
        return bindings.values().stream().anyMatch(b -> b.game() != 0 || b.rules() instanceof TableRules);
    }

    Map<Long, HostedRooms.Binding> matches() {
        var matches = new HashMap<Long, HostedRooms.Binding>();
        var pins = pins();
        bindings.forEach((room, binding) -> {
            if (binding.rules() instanceof StateRules rules && !(rules instanceof TableRules)) {
                matches.put(room, new HostedRooms.Binding(binding.module(), pins.get(room), rules));
            }
        });
        return Map.copyOf(matches);
    }

    Map<Long, DuelTable.Binding> tables() {
        var pins = pins();
        var tables = new HashMap<Long, DuelTable.Binding>();
        bindings.forEach((room, binding) -> {
            if (binding.rules() instanceof TableRules rules) {
                tables.put(room, new DuelTable.Binding(binding.module(), pins.get(room), rules));
            }
        });
        return Map.copyOf(tables);
    }

    RuntimeNode.RoomConfig config(long room, WalletCommands commands, Consumer<RoomHost> events) {
        return bindings.get(room).config(commands, events);
    }

    /** Đăng ký từng phòng cùng cấu hình trong một giao dịch. Không ghi đè ràng buộc của phòng cũ. */
    void register(DataSource source) throws SQLException {
        verified = Map.of();
        try (var connection = source.getConnection()) {
            connection.setAutoCommit(false);
            try (var lock = connection.createStatement();
                 var create = connection.prepareStatement("SELECT bzn_room_create(?)");
                 var history = connection.prepareStatement("""
                    SELECT kind FROM room_journal WHERE room_id = ? AND kind <> 4 AND NOT (
                        CASE CAST(? AS text)
                            WHEN 'manual' THEN kind BETWEEN 1 AND 10
                            WHEN 'round' THEN kind BETWEEN 1 AND 12
                            WHEN 'instant' THEN kind IN (13, 14)
                            WHEN 'state' THEN kind = 15
                            ELSE false
                        END
                    ) LIMIT 1
                    """);
                 var insert = connection.prepareStatement("""
                    INSERT INTO room_module(room_id, module_id, rules_version, archetype, game_id, betting_ms)
                    VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (room_id) DO NOTHING
                    """)) {
                lock.execute("LOCK TABLE room_module IN SHARE ROW EXCLUSIVE MODE");
                for (var entry : bindings.entrySet()) {
                    Binding b = entry.getValue();
                    create.setLong(1, entry.getKey());
                    create.execute();
                    insert.setLong(1, entry.getKey());
                    insert.setString(2, b.module());
                    insert.setInt(3, b.version());
                    insert.setString(4, b.type());
                    insert.setLong(5, b.game());
                    insert.setLong(6, b.bettingMillis());
                    if (insert.executeUpdate() == 1) {
                        // Trước V8 chỉ có mã loại bản ghi. Bản ghi chuyển chủ (4) dùng chung mọi loại phòng.
                        history.setLong(1, entry.getKey());
                        history.setString(2, b.type());
                        try (var rows = history.executeQuery()) {
                            if (rows.next()) {
                                throw new IllegalStateException("Lịch sử phòng không khớp loại module: " + entry.getKey());
                            }
                        }
                    }
                }
                for (var entry : bindings.entrySet()) {
                    pin(connection, entry.getKey(), entry.getValue());
                }
                var pins = verify(connection);
                connection.commit();
                verified = pins;
            } catch (RuntimeException | SQLException e) {
                connection.rollback();
                throw e;
            }
        }
    }

    void verify(DataSource source) throws SQLException {
        verified = Map.of();
        try (var connection = source.getConnection()) {
            verified = verify(connection);
        }
    }

    void upgrade(DataSource source, long room, int previous, long expectedSeq) throws SQLException {
        Binding next = bindings.get(room);
        if (next == null || next.rules() == null || next.version() <= previous || expectedSeq < 0) {
            throw new IllegalArgumentException("Phòng, phiên bản hoặc vị trí nâng luật không hợp lệ");
        }
        PackageUpgrade.apply(source, room, previous, expectedSeq, next, ids);
    }

    private void pin(Connection c, long room, Binding b) throws SQLException {
        try (var statement = c.prepareStatement("""
                UPDATE room_module m SET package_sha256=?,view_scope=?,binding_id=?
                 WHERE m.room_id=? AND binding_id IS NULL AND NOT EXISTS(
                   SELECT FROM room_head h JOIN node_lease l ON h.owner_node=l.node_id
                    WHERE h.room_id=m.room_id AND l.expires_at>clock_timestamp())
                """)) {
            UUID pin = ids.next();
            statement.setString(1, b.sha());
            statement.setString(2, b.scope());
            statement.setObject(3, pin);
            statement.setLong(4, room);
            if (statement.executeUpdate() == 1) {
                try (var fence = c.prepareStatement("""
                        UPDATE room_head SET owner_node=NULL,owner_epoch=owner_epoch+1,updated_at=clock_timestamp()
                        WHERE room_id=? AND owner_node IS NOT NULL
                        """)) {
                    fence.setLong(1, room);
                    fence.executeUpdate();
                }
                remember(c, room, b, pin);
            }
        }
    }

    static void remember(Connection c, long room, Binding b, UUID pin) throws SQLException {
        try (var save = c.prepareStatement("""
                INSERT INTO room_rule_package(module_id,rules_version,package_sha256,archetype,view_scope)
                VALUES (?,?,?,?,?) ON CONFLICT (module_id,rules_version) DO UPDATE
                   SET module_id=excluded.module_id
                 WHERE room_rule_package.package_sha256=excluded.package_sha256
                   AND room_rule_package.view_scope=excluded.view_scope
                   AND room_rule_package.archetype=excluded.archetype
                """);
             var history = c.prepareStatement("""
                INSERT INTO room_package_history(room_id,rules_version,package_sha256,binding_id,at_seq)
                SELECT room_id,?,?,?,last_seq FROM room_head WHERE room_id=?
                """)) {
            save.setString(1, b.module());
            save.setInt(2, b.version());
            save.setString(3, b.sha());
            save.setString(4, b.type());
            save.setString(5, b.scope());
            if (save.executeUpdate() != 1) {
                throw new IllegalStateException("Cùng phiên bản có nội dung khác cho phòng " + room);
            }
            history.setInt(1, b.version());
            history.setString(2, b.sha());
            history.setObject(3, pin);
            history.setLong(4, room);
            if (history.executeUpdate() != 1) {
                throw new IllegalStateException("Không ghi được lịch sử gói " + room);
            }
        }
    }

    private Map<Long, UUID> verify(Connection connection) throws SQLException {
        var pins = new HashMap<Long, UUID>();
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("""
                     SELECT m.room_id,m.module_id,m.rules_version,m.archetype,m.game_id,m.betting_ms,
                            m.package_sha256,m.view_scope,CASE WHEN p.module_id IS NOT NULL THEN h.binding_id END,
                            EXISTS (SELECT FROM duel_table t WHERE t.room_id=m.room_id)
                       FROM room_module m
                       LEFT JOIN room_package_history h USING (room_id,rules_version,package_sha256,binding_id)
                       LEFT JOIN room_rule_package p ON p.module_id=m.module_id AND p.rules_version=m.rules_version
                         AND p.package_sha256=m.package_sha256 AND p.archetype=m.archetype AND p.view_scope=m.view_scope
                     """)) {
            int found = 0;
            while (rows.next()) {
                long room = rows.getLong(1);
                Binding b = bindings.get(room);
                if (b == null || !b.module().equals(rows.getString(2)) || b.version() != rows.getInt(3)
                        || !b.type().equals(rows.getString(4)) || b.game() != rows.getLong(5)
                        || b.bettingMillis() != rows.getLong(6) || !b.sha().equals(rows.getString(7))
                        || !b.scope().equals(rows.getString(8)) || rows.getObject(9) == null
                        || (rows.getBoolean(10) && !(b.rules() instanceof TableRules))) {
                    throw new IllegalStateException("Cấu hình module khác journal của phòng " + room);
                }
                pins.put(room, rows.getObject(9, UUID.class));
                found++;
            }
            if (found != bindings.size()) {
                throw new IllegalStateException("Thiếu cấu hình phòng trong journal, cần chạy room-migrate");
            }
            return Map.copyOf(pins);
        }
    }
}
