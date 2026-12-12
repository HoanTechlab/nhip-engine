package bzn.cell;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.GameRules;
import bzn.cluster.room.InstantRules;
import bzn.cluster.room.RoomHost;
import bzn.cluster.room.RoundRules;
import bzn.cluster.room.StateRules;
import bzn.core.id.Uuid7;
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
import java.util.function.Consumer;
import javax.sql.DataSource;

/** Cấu hình cố định trong một lần chạy. Chỉ tạo luật cho module có phòng được gán tường minh. */
final class RoomCatalog {
    private static final String MANUAL = "manual";
    private static final String PREFIX = "BZN_ROOM_";
    private final Map<Long, Binding> bindings = new TreeMap<>();

    private record Binding(String module, long game, GameRules rules) {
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
        return new RoomCatalog(env, ServiceLoader.load(GameModule.class));
    }

    RoomCatalog(Map<String, String> env, Iterable<GameModule> modules) {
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
            if (!MANUAL.equals(id)) {
                var module = registry.get(id);
                if (module == null) {
                    throw new IllegalArgumentException("Thiếu module cho phòng " + room + ": " + id);
                }
                String setting = PREFIX + id.toUpperCase(Locale.ROOT).replace('-', '_') + "_BET_MS";
                long duration = Long.parseLong(env.getOrDefault(setting, "12000"));
                rules = Objects.requireNonNull(module.create(new GameModule.Context(room, random::nextInt, duration)));
            }
            Binding binding = new Binding(id, game, rules);
            if ((rules instanceof StateRules ? game != 0 : game <= 0) || binding.version() <= 0
                    || rules instanceof RoundRules && binding.bettingMillis() <= 0) {
                throw new IllegalArgumentException("Thông số module không hợp lệ cho phòng " + room);
            }
            bindings.put(room, binding);
        }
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

    boolean usesWallet() {
        return bindings.values().stream().anyMatch(b -> b.game() != 0);
    }

    RuntimeNode.RoomConfig config(long room, WalletCommands commands, Consumer<RoomHost> events) {
        return bindings.get(room).config(commands, events);
    }

    /** Đăng ký từng phòng cùng cấu hình trong một giao dịch. Không ghi đè ràng buộc của phòng cũ. */
    void register(DataSource source) throws SQLException {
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
                verify(connection);
                connection.commit();
            } catch (RuntimeException | SQLException e) {
                connection.rollback();
                throw e;
            }
        }
    }

    void verify(DataSource source) throws SQLException {
        try (var connection = source.getConnection()) {
            verify(connection);
        }
    }

    private void verify(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("""
                     SELECT room_id, module_id, rules_version, archetype, game_id, betting_ms FROM room_module
                     """)) {
            int found = 0;
            while (rows.next()) {
                long room = rows.getLong(1);
                Binding b = bindings.get(room);
                if (b == null || !b.module().equals(rows.getString(2)) || b.version() != rows.getInt(3)
                        || !b.type().equals(rows.getString(4)) || b.game() != rows.getLong(5)
                        || b.bettingMillis() != rows.getLong(6)) {
                    throw new IllegalStateException("Cấu hình module khác journal của phòng " + room);
                }
                found++;
            }
            if (found != bindings.size()) {
                throw new IllegalStateException("Thiếu cấu hình phòng trong journal, cần chạy room-migrate");
            }
        }
    }
}
