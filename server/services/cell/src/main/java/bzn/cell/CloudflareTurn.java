package bzn.cell;

import static java.nio.charset.StandardCharsets.UTF_8;

import bzn.protocol.client.v1alpha1.VoiceAccess;
import com.nimbusds.jose.util.JSONObjectUtils;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.text.ParseException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

/** TURN được quản lý. Máy chủ chỉ gọi nhà cung cấp khi một ghế hợp lệ vào hoặc gia hạn thoại. */
final class CloudflareTurn implements TurnCredentials {
    private static final Pattern ADDRESS = Pattern.compile(
            "turn:turn\\.cloudflare\\.com:(3478|443)\\?transport=udp|"
            + "turn:turn\\.cloudflare\\.com:3478\\?transport=tcp|"
            + "turns:turn\\.cloudflare\\.com:(5349|443)\\?transport=tcp");
    private static final int TTL = 600;
    private static final int CAPACITY = 1024;
    private final LinkedHashMap<Long, Grant> cache = new LinkedHashMap<>(32, 0.75f, true);
    private final Semaphore slots = new Semaphore(8);
    private final Source source;
    private volatile long retryAt;

    @FunctionalInterface
    interface Source extends AutoCloseable {
        String fetch() throws IOException, InterruptedException;
        @Override default void close() {}
    }

    private record Grant(long expires, String username, String credential, List<String> urls) {
        @Override public String toString() { return "Grant[redacted]"; }
    }

    CloudflareTurn(List<String> keys) {
        this(remote(keys));
    }

    CloudflareTurn(Source source) {
        this.source = source;
    }

    private static Source remote(List<String> keys) {
        if (keys.size() != 2 || !keys.getFirst().matches("[a-zA-Z0-9_-]{8,128}")
                || !keys.getLast().matches("[!-~]{16,2048}")) {
            throw new IllegalArgumentException("Tệp TURN cần mã khóa và token riêng trên hai dòng");
        }
        var request = HttpRequest.newBuilder(URI.create("https://rtc.live.cloudflare.com/v1/turn/keys/"
                        + keys.getFirst() + "/credentials/generate-ice-servers"))
                .header("Authorization", "Bearer " + keys.getLast())
                .header("Content-Type", "application/json")
                .timeout(Duration.ofMillis(1650))
                .POST(HttpRequest.BodyPublishers.ofString("{\"ttl\":" + TTL + "}")).build();
        return new Source() {
            private final HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(1000)).followRedirects(HttpClient.Redirect.NEVER).build();

            @Override public String fetch() throws IOException, InterruptedException {
                var response = client.send(request, BodyHandlers.limiting(BodyHandlers.ofString(UTF_8), 16_384));
                if (response.statusCode() != 201 && response.statusCode() != 200) {
                    throw new IOException("Dịch vụ TURN từ chối cấp quyền");
                }
                return response.body();
            }

            @Override public void close() { client.close(); }
        };
    }

    private static Grant parse(String json, long now) throws ParseException {
        if (JSONObjectUtils.parse(json).get("iceServers") instanceof List<?> servers) {
            for (Object server : servers) {
                if (!(server instanceof Map<?, ?> item) || !(item.get("urls") instanceof List<?> urls)
                        || !(item.get("username") instanceof String username) || username.isBlank() || username.length() > 512
                        || !(item.get("credential") instanceof String token) || token.isBlank() || token.length() > 1024) continue;
                var allowed = urls.stream().filter(String.class::isInstance).map(String.class::cast)
                        .filter(url -> ADDRESS.matcher(url).matches()).distinct().toList();
                if (!allowed.isEmpty()) return new Grant(now + TTL * 1000L, username, token, allowed);
            }
        }
        throw new ParseException("Thiếu địa chỉ TURN hợp lệ", 0);
    }

    @Override public boolean grant(VoiceAccess.Builder access, long now, long user) {
        // LobbyJobs tuần tự hóa theo người chơi. Không giữ khóa bộ đệm hay kết nối DB trong khi gọi HTTPS.
        Grant grant;
        synchronized (cache) { grant = cache.get(user); }
        if (grant == null || grant.expires() - now <= TTL * 500L || grant.expires() - now > TTL * 1000L) {
            if (now < retryAt || !slots.tryAcquire()) return false;
            try {
                grant = parse(source.fetch(), now);
                synchronized (cache) {
                    cache.put(user, grant);
                    if (cache.size() > CAPACITY) cache.pollFirstEntry();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            } catch (IOException | ParseException | RuntimeException e) {
                // Không ghi phản hồi, đường dẫn mang mã khóa, hoặc lỗi thư viện chứa header.
                retryAt = now + 5_000;
                return false;
            } finally {
                slots.release();
            }
        }
        access.addAllUrls(grant.urls()).setUsername(grant.username()).setCredential(grant.credential())
                .setTtlSeconds((int) ((grant.expires() - now) / 1000));
        return true;
    }

    @Override public void close() {
        source.close();
        synchronized (cache) { cache.clear(); }
    }
}
