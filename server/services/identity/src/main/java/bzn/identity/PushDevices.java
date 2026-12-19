package bzn.identity;

import bzn.core.time.Clock;
import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jose.crypto.DirectEncrypter;
import com.nimbusds.jose.util.JSONObjectUtils;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Đăng ký theo phiên. Chỉ thiết bị đã đồng ý trước khi có tin mới được nhận bản đẩy dự phòng. */
final class PushDevices {
    private static final System.Logger LOG = System.getLogger(PushDevices.class.getName());
    private final String publicKey;
    private final boolean mobile;
    private final DirectEncrypter encrypter;
    private final DirectDecrypter decrypter;
    private final IdentityStore store;
    private final Clock clock;

    PushDevices(IdentityStore store, Clock clock, String config, boolean mobile) throws ParseException, JOSEException {
        this.store = store;
        this.clock = clock;
        var keys = JSONObjectUtils.parse(config);
        publicKey = required(keys, "publicKey", "[a-zA-Z0-9_-]{87}");
        var secret = Base64.getUrlDecoder().decode(required(keys, "storageKey", "[a-zA-Z0-9_-]{43}"));
        this.mobile = mobile;
        encrypter = new DirectEncrypter(secret);
        decrypter = new DirectDecrypter(secret);
    }

    private static String required(Map<String,Object> data, String name, String pattern) {
        if (data.get(name) instanceof String value && value.matches(pattern)) return value;
        throw new IllegalArgumentException();
    }

    private static Map<String,Object> subscription(String platform, Map<String,Object> data) {
        if (!platform.equals("web"))
            return Map.of("fid", required(data, "fid", "[a-zA-Z0-9_-]{22}"));
        String endpoint = required(data, "endpoint", "https://[!-~]{10,1300}");
        URI url = URI.create(endpoint);
        if (url.getPort() != -1 || url.getUserInfo() != null || url.getFragment() != null
                || url.getHost() == null || url.getPath().length() < 2
                || !Set.of("fcm.googleapis.com","updates.push.services.mozilla.com","web.push.apple.com")
                        .contains(url.getHost())) throw new IllegalArgumentException();
        return Map.of("endpoint", endpoint, "keys", Map.of("auth", required(data,"auth","[a-zA-Z0-9_-]{22}"),
                "p256dh", required(data,"p256dh","[a-zA-Z0-9_-]{87}")));
    }

    Map<String,Object> device(Connection c, UUID session, String action, Map<String,Object> data) throws SQLException {
        String platform = required(data, "platform", "web|android|ios");
        if (!platform.equals("web") && !mobile) throw new IllegalArgumentException();
        if (!action.equals("device")) {
            try (var q = c.prepareStatement("DELETE FROM notification_device WHERE session_id=? AND platform=?")) {
                q.setObject(1, session);
                q.setString(2, platform);
                q.executeUpdate();
            }
            if (action.equals("subscribe")) {
                var sub = subscription(platform, data);
                var protectedSub = new JWEObject(new JWEHeader(JWEAlgorithm.DIR, EncryptionMethod.A256GCM), new Payload(sub));
                try {
                    protectedSub.encrypt(encrypter);
                } catch (JOSEException e) {
                    throw new IllegalStateException(e);
                }
                try (var q = c.prepareStatement("""
                        INSERT INTO notification_device(fingerprint, session_id, platform, subscription, bound_ms)
                        VALUES (?,?,?,?,?) ON CONFLICT (fingerprint) DO UPDATE
                        SET session_id=excluded.session_id, platform=excluded.platform,
                            subscription=excluded.subscription, bound_ms=excluded.bound_ms
                        """)) {
                    q.setBytes(1, IdentityService.tokenDigest(sub.getOrDefault("endpoint", sub.get("fid")).toString()));
                    q.setObject(2, session);
                    q.setString(3, platform);
                    q.setString(4, protectedSub.serialize());
                    q.setLong(5, clock.millis());
                    q.executeUpdate();
                }
            }
        }
        try (var q = c.prepareStatement("SELECT 1 FROM notification_device WHERE session_id=? AND platform=?")) {
            q.setObject(1, session);
            q.setString(2, platform);
            try (var r = q.executeQuery()) {
                return Map.of("key", publicKey, "enabled", r.next(), "mobile", mobile);
            }
        }
    }

    // Cùng cột claimed với trình duyệt đang mở. Không giữ khóa hoặc kết nối DB khi chờ mạng.
    List<Map<String,Object>> reserve() {
        long now = clock.millis();
        return store.inTransaction(c -> {
            var batch = new ArrayList<Map<String,Object>>();
            try (var q = c.prepareStatement("""
                    WITH due AS (
                        SELECT n.id,d.platform,d.subscription,coalesce(o.sound,true) AS sound,
                               coalesce(o.vibration,true) AS vibration
                        FROM player_notification n
                        LEFT JOIN notification_options o ON n.user_id=o.user_id
                        JOIN LATERAL (
                            SELECT d.* FROM notification_device d JOIN identity_session s USING(session_id)
                            WHERE s.user_id=n.user_id AND NOT s.revoked AND s.expires_ms>?
                              AND d.bound_ms<=n.created_ms AND (? OR d.platform='web')
                            ORDER BY d.bound_ms DESC LIMIT 1
                        ) d ON true
                        WHERE NOT n.claimed AND NOT n.is_read AND NOT coalesce(o.quiet,false)
                          AND n.created_ms BETWEEN ? AND ? AND n.expires_ms>?
                        ORDER BY n.id LIMIT 16 FOR UPDATE OF n SKIP LOCKED
                    )
                    UPDATE player_notification n SET claimed=true FROM due
                    WHERE n.id=due.id AND NOT n.claimed AND NOT n.is_read
                    RETURNING n.id,n.expires_ms,due.platform,due.subscription,due.sound,due.vibration
                    """)) {
                q.setLong(1, now);
                q.setBoolean(2, mobile);
                q.setLong(3, now - 60_000);
                q.setLong(4, now - 4_000);
                q.setLong(5, now + 1_000);
                try (var rows = q.executeQuery()) {
                    while (rows.next()) {
                        batch.add(Map.of("id", rows.getString(1), "expires", rows.getLong(2),
                                "platform", rows.getString(3), "sealed", rows.getString(4),
                                "sound", rows.getBoolean(5), "vibration", rows.getBoolean(6)));
                    }
                }
            }
            return batch;
        });
    }

    void send(String node, String script) {
        try {
            var jobs = reserve();
            if (jobs.isEmpty()) return;
            var requests = new ArrayList<Map<String,Object>>();
            for (var job : jobs) {
                var input = new java.util.HashMap<>(job);
                var sealed = JWEObject.parse(input.remove("sealed").toString());
                sealed.decrypt(decrypter);
                input.put("subscription", sealed.getPayload().toJSONObject());
                requests.add(input);
            }
            var builder = new ProcessBuilder(node, script).redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().keySet().retainAll(Set.of("BZN_ID_PUSH_FILE", "BZN_ID_FIREBASE_FILE"));
            var child = builder.start();
            try {
                try (var stdin = child.getOutputStream()) {
                    stdin.write(JSONObjectUtils.toJSONString(Map.of("batch", requests)).getBytes(StandardCharsets.UTF_8));
                }
                if (!child.waitFor(12, TimeUnit.SECONDS) || child.exitValue() != 0) throw new IOException();
                var status = JSONObjectUtils.parse(new String(child.getInputStream().readNBytes(2048), StandardCharsets.UTF_8));
                for (var job : jobs) {
                    Object state = status.get(job.get("id"));
                    if ("gone".equals(state)) remove(job.get("sealed").toString());
                    else if (!"sent".equals(state)) LOG.log(System.Logger.Level.WARNING,"Chưa chuyển được thông báo nền");
                }
            } finally {
                if (child.isAlive()) child.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | IOException | ParseException | JOSEException e) {
            LOG.log(System.Logger.Level.WARNING,"Thông báo nền gặp lỗi, giữ bản trong hộp thư");
        }
    }

    private void remove(String sealed) {
        store.inTransaction(c -> {
            try (var q = c.prepareStatement("DELETE FROM notification_device WHERE subscription=?")) {
                q.setString(1, sealed);
                q.executeUpdate();
            }
            return null;
        });
    }
}
