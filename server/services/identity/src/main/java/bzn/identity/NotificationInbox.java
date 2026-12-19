package bzn.identity;

import bzn.core.time.Clock;
import bzn.identity.IdentityService.Error;
import bzn.identity.IdentityService.Rejected;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;

/** Hộp thư chung. Mã tài khoản trong lệnh chỉ để phát hiện đổi người khi dùng chung trình duyệt. */
final class NotificationInbox {
    enum Kind { LOGIN, PASSWORD, RECOVERY, LINK, UNLINK, SIGN_OUT, INVITE, KICK, IDLE }

    private static final int PAGE = 20;
    private static final long RETENTION = Duration.ofDays(30).toMillis();
    private final IdentityStore store;
    private final PlayerAccess players;
    private final Clock clock;
    private PushDevices devices;

    void enablePush(PushDevices devices) {
        this.devices = devices;
    }

    NotificationInbox(IdentityStore store, PlayerAccess players, Clock clock) {
        this.store = store;
        this.players = players;
        this.clock = clock;
    }

    void account(Connection c, long user, Kind kind) throws SQLException {
        long now = clock.millis();
        append(c, user, kind, UUID.randomUUID().toString(), 0, now, now + 60_000);
    }

    void room(long user, Kind kind, String event, long room, long expires) {
        long now = clock.millis();
        if (room <= 0 || user <= 0 || bzn.core.id.GuestIds.isGuest(user) || expires <= now) return;
        store.inTransaction(c -> {
            append(c, user, kind, event, room, now, expires);
            return null;
        });
    }

    private static void append(Connection c, long user, Kind kind, String key, long room, long now,
                               long expires) throws SQLException {
        try (var q = c.prepareStatement("""
                INSERT INTO player_notification(user_id,event_key,kind,room_id,created_ms,expires_ms,claimed)
                SELECT a.user_id,?,?,?,?,?,COALESCE(o.quiet,false) FROM identity_account a
                LEFT JOIN notification_options o USING(user_id) WHERE a.user_id=? AND a.login_method<>'OTP'
                ON CONFLICT (user_id,event_key) DO NOTHING RETURNING id
                """)) {
            q.setString(1, kind + ":" + key);
            q.setString(2, kind.name());
            q.setLong(3, room);
            q.setLong(4, now);
            q.setLong(5, expires);
            q.setLong(6, user);
            try (var r = q.executeQuery()) {
                if (r.next()) changed(c, user, r.getLong(1));
            }
        }
    }

    private static void changed(Connection c, long user, long alert) throws SQLException {
        try (var q = c.prepareStatement("""
                INSERT INTO notification_outbox(user_id,alert_id) VALUES (?,?)
                ON CONFLICT (user_id) DO UPDATE SET alert_id=greatest(notification_outbox.alert_id,excluded.alert_id)
                """)) {
            q.setLong(1, user);
            q.setLong(2, alert);
            q.executeUpdate();
        }
    }

    private static String field(Map<String,Object> data, String name) {
        if (data.get(name) instanceof String value) return value;
        throw new IllegalArgumentException();
    }

    private static long number(Map<String,Object> data, String name) {
        String input = field(data, name);
        if (!input.matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException();
        return Long.parseLong(input);
    }

    Map<String,Object> command(String token, Map<String,Object> data) {
        return store.inTransaction(c -> {
            var actor = players.current(c, token);
            if (actor == null) throw new Rejected(Error.INVALID_REFRESH);
            long user = actor.user();
            if (!Long.toString(user).equals(field(data, "owner"))) throw new Rejected(Error.ACCOUNT_CHANGED);
            long now = clock.millis();
            String action = field(data, "action");
            switch (action) {
                case "list" -> {
                    long before = data.containsKey("before") ? number(data, "before") : Long.MAX_VALUE;
                    return page(c, user, before, now);
                }
                case "read", "readAll" -> {
                    String op = action.equals("read") ? "=" : "<=";
                    try (var q = c.prepareStatement("UPDATE player_notification SET is_read=true "
                            + "WHERE user_id=? AND NOT is_read AND id" + op + "?")) {
                        q.setLong(1, user);
                        q.setLong(2, number(data, "id"));
                        if (q.executeUpdate() > 0) changed(c, user, 0);
                    }
                }
                case "set" -> {
                    String name = field(data, "name");
                    if (!java.util.Set.of("sound","vibration","quiet").contains(name))
                        throw new IllegalArgumentException();
                    String value = field(data, "value");
                    if (!value.equals("true") && !value.equals("false")) throw new IllegalArgumentException();
                    try (var q = c.prepareStatement("INSERT INTO notification_options(user_id," + name
                            + ") VALUES (?,?) ON CONFLICT (user_id) DO UPDATE SET " + name + "=excluded." + name)) {
                        q.setLong(1, user);
                        q.setBoolean(2, Boolean.parseBoolean(value));
                        q.executeUpdate();
                    }
                    changed(c, user, 0);
                }
                case "device", "subscribe", "unsubscribe" -> {
                    if (devices == null) {
                        if (!action.equals("device")) throw new IllegalArgumentException();
                        return Map.of("key", "", "enabled", false, "mobile", false);
                    }
                    return devices.device(c, actor.session(), action, data);
                }
                case "claim", "turn" -> {
                    var opts = options(c, user);
                    boolean allowed = !opts.get("quiet");
                    boolean won = allowed && (action.equals("claim")
                            ? claim(c, user, number(data, "id"), now)
                            : turn(c, user, field(data, "key"), now));
                    return Map.of("claimed", won, "options", opts);
                }
                default -> throw new IllegalArgumentException();
            }
            return page(c, user, Long.MAX_VALUE, now);
        });
    }

    private static boolean claim(Connection c, long user, long id, long now) throws SQLException {
        try (var q = c.prepareStatement("""
                UPDATE player_notification SET claimed=true
                WHERE user_id=? AND id=? AND NOT is_read AND NOT claimed AND expires_ms>? AND created_ms>?
                """)) {
            q.setLong(1, user);
            q.setLong(2, id);
            q.setLong(3, now);
            q.setLong(4, now - 15_000);
            return q.executeUpdate() == 1;
        }
    }

    private static boolean turn(Connection c, long user, String key, long now) throws SQLException {
        if (!key.matches(user + "(-[0-9]{1,20}){3}")) throw new IllegalArgumentException();
        try (var q = c.prepareStatement("""
                INSERT INTO notification_turn(user_id,turn_key,created_ms) VALUES (?,?,?)
                ON CONFLICT DO NOTHING
                """)) {
            q.setLong(1, user);
            q.setString(2, key);
            q.setLong(3, now);
            return q.executeUpdate() == 1;
        }
    }

    private static Map<String,Boolean> options(Connection c, long user) throws SQLException {
        try (var q = c.prepareStatement("SELECT sound,vibration,quiet FROM notification_options WHERE user_id=?")) {
            q.setLong(1, user);
            try (var r = q.executeQuery()) {
                boolean has = r.next();
                return Map.of("sound", !has || r.getBoolean(1), "vibration", !has || r.getBoolean(2),
                        "quiet", has && r.getBoolean(3));
            }
        }
    }

    private static Map<String,Object> page(Connection c, long user, long before, long now) throws SQLException {
        var items = new ArrayList<Map<String,Object>>();
        boolean more = false;
        try (var q = c.prepareStatement("""
                SELECT id,kind,room_id,created_ms,is_read,expires_ms FROM player_notification
                WHERE user_id=? AND id<? ORDER BY id DESC LIMIT ?
                """)) {
            q.setLong(1, user);
            q.setLong(2, before);
            q.setInt(3, PAGE + 1);
            try (var r = q.executeQuery()) {
                while (r.next()) {
                    if (items.size() == PAGE) {
                        more = true;
                        break;
                    }
                    items.add(Map.of("id", r.getString(1), "kind", r.getString(2), "room", r.getString(3),
                            "at", r.getLong(4), "read", r.getBoolean(5), "expired", r.getLong(6) <= now));
                }
            }
        }
        try (var q = c.prepareStatement("SELECT count(*) FROM player_notification WHERE user_id=? AND NOT is_read")) {
            q.setLong(1, user);
            try (var r = q.executeQuery()) {
                r.next();
                return Map.of("items", items, "unread", r.getLong(1), "more", more, "options", options(c, user));
            }
        }
    }

    void purge() {
        store.inTransaction(c -> {
            long now = clock.millis();
            try (var old = c.prepareStatement("DELETE FROM player_notification WHERE created_ms<?");
                    var turns = c.prepareStatement("DELETE FROM notification_turn WHERE created_ms<?")) {
                old.setLong(1, now - RETENTION);
                turns.setLong(1, now - 600_000);
                old.executeUpdate();
                turns.executeUpdate();
            }
            return null;
        });
    }
}
