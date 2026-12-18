package bzn.identity;

import static java.nio.charset.StandardCharsets.UTF_8;

import bzn.core.time.Clock;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.stream.Collectors;

/** Mỗi nhà cung cấp có đường trở về riêng. Không cho trình duyệt chỉ định đích đổi mã. */
interface OAuthProvider {
    String clientId();
    String authorize(String state, String browser);
    String subject(String code, String browser) throws Exception;

    static String path(String provider) {
        return "/identity/oauth/" + provider + "/callback";
    }

    static OAuthProvider create(String name, String config, String origin, Clock clock) throws Exception {
        Map<String,Object> json = JSONObjectUtils.parse(config);
        String id = (String) json.get("clientId");
        String secret = (String) json.get("clientSecret");
        boolean google = "google".equals(name);
        if (!origin.startsWith("https://") || id == null || secret == null || !secret.matches("[A-Za-z0-9._~-]{12,256}")
                || !(google ? id.matches("[a-z0-9-]{5,200}\\.apps\\.googleusercontent\\.com")
                            : "facebook".equals(name) && id.matches("[0-9]{5,32}")))
            throw new IllegalArgumentException("Cấu hình nhà cung cấp đăng nhập không hợp lệ");
        String redirect = origin + path(name);
        return google ? new Google(id, secret, redirect, clock, Transport.DEFAULT)
                : new Facebook(id, secret, redirect, clock, Transport.DEFAULT);
    }

    static String form(Map<String,String> fields) {
        return fields.entrySet().stream().map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), UTF_8))
                .collect(Collectors.joining("&"));
    }

    static String digest(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(IdentityService.tokenDigest(text));
    }

    interface Transport {
        Map<String,Object> send(HttpRequest.Builder request) throws Exception;
        HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        Transport DEFAULT = builder -> {
            var request = builder.header("Accept", "application/json").timeout(Duration.ofSeconds(7)).build();
            var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200 || response.body().length > 131072) throw new IllegalArgumentException();
            return JSONObjectUtils.parse(new String(response.body(), UTF_8));
        };
    }

    final class Google implements OAuthProvider {
        private final String id;
        private final String secret;
        private final String redirect;
        private final Clock clock;
        private final Transport transport;
        private JWKSet keys;
        private long loadedAt;

        Google(String id, String secret, String redirect, Clock clock, Transport transport) {
            this.id = id;
            this.secret = secret;
            this.redirect = redirect;
            this.clock = clock;
            this.transport = transport;
        }

        @Override public String clientId() { return id; }

        @Override public String authorize(String state, String browser) {
            return "https://accounts.google.com/o/oauth2/v2/auth?" + form(Map.of(
                    "client_id", id, "redirect_uri", redirect, "response_type", "code", "scope", "openid",
                    "state", state, "nonce", digest("nonce/" + browser), "prompt", "select_account",
                    "code_challenge", digest(browser), "code_challenge_method", "S256"));
        }

        @Override public String subject(String code, String browser) throws Exception {
            var data = transport.send(HttpRequest.newBuilder(URI.create("https://oauth2.googleapis.com/token"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form(Map.of("client_id", id, "client_secret", secret,
                            "redirect_uri", redirect, "grant_type", "authorization_code",
                            "code", code, "code_verifier", browser)))));
            var jwt = SignedJWT.parse((String) data.get("id_token"));
            var header = jwt.getHeader();
            if (!JWSAlgorithm.RS256.equals(header.getAlgorithm()) || header.getKeyID() == null
                    || !jwt.verify(new RSASSAVerifier(key(header.getKeyID()))))
                throw new IllegalArgumentException();
            var claims = jwt.getJWTClaimsSet();
            long now = clock.millis();
            if (!("https://accounts.google.com".equals(claims.getIssuer()) || "accounts.google.com".equals(claims.getIssuer()))
                    || !claims.getAudience().equals(java.util.List.of(id))
                    || (claims.getClaim("azp") != null && !id.equals(claims.getClaim("azp")))
                    || claims.getExpirationTime() == null || claims.getExpirationTime().getTime() <= now
                    || claims.getIssueTime() == null || claims.getIssueTime().getTime() > now + 60_000
                    || (claims.getNotBeforeTime() != null && claims.getNotBeforeTime().getTime() > now + 60_000)
                    || !digest("nonce/" + browser).equals(claims.getStringClaim("nonce")))
                throw new IllegalArgumentException();
            return claims.getSubject();
        }

        private synchronized RSAKey key(String kid) throws Exception {
            long age = clock.millis() - loadedAt;
            if (keys == null || age >= 3_600_000 || (age > 15_000 && keys.getKeyByKeyId(kid) == null)) {
                keys = JWKSet.parse(transport.send(HttpRequest.newBuilder(
                        URI.create("https://www.googleapis.com/oauth2/v3/certs")).GET()));
                loadedAt = clock.millis();
            }
            if (!(keys.getKeyByKeyId(kid) instanceof RSAKey key) || key.isPrivate()
                    || (key.getKeyUse() != null && !KeyUse.SIGNATURE.equals(key.getKeyUse()))
                    || (key.getAlgorithm() != null && !JWSAlgorithm.RS256.equals(key.getAlgorithm())))
                throw new IllegalArgumentException();
            return key;
        }
    }

    final class Facebook implements OAuthProvider {
        private static final String VERSION = "v26.0";
        private static final String GRAPH = "https://graph.facebook.com/" + VERSION;
        private final String id;
        private final String secret;
        private final String redirect;
        private final Clock clock;
        private final Transport transport;

        Facebook(String id, String secret, String redirect, Clock clock, Transport transport) {
            this.id = id;
            this.secret = secret;
            this.redirect = redirect;
            this.clock = clock;
            this.transport = transport;
        }

        @Override public String clientId() { return id; }

        @Override public String authorize(String state, String browser) {
            return "https://www.facebook.com/" + VERSION + "/dialog/oauth?" + form(Map.of(
                    "client_id", id, "redirect_uri", redirect, "response_type", "code",
                    "scope", "public_profile", "state", state));
        }

        @Override public String subject(String code, String browser) throws Exception {
            // Chỉ kết nối máy chủ với Meta. Không đưa URL hay nội dung phản hồi vào nhật ký.
            var result = transport.send(HttpRequest.newBuilder(URI.create(GRAPH + "/oauth/access_token?" + form(Map.of(
                    "client_id", id, "client_secret", secret, "code", code, "redirect_uri", redirect)))).GET());
            if (!(result.get("access_token") instanceof String token) || token.isBlank()) throw new IllegalArgumentException();
            var info = transport.send(HttpRequest.newBuilder(URI.create(GRAPH + "/debug_token?"
                    + form(Map.of("input_token", token)))).header("Authorization", "Bearer " + id + "|" + secret).GET());
            if (!(info.get("data") instanceof Map<?,?> data) || !Boolean.TRUE.equals(data.get("is_valid"))
                    || !id.equals(String.valueOf(data.get("app_id"))) || !"USER".equals(data.get("type"))
                    || !(data.get("expires_at") instanceof Number expiry) || expiry.longValue() <= clock.millis() / 1000
                    || (data.get("data_access_expires_at") instanceof Number until && until.longValue() > 0
                        && until.longValue() <= clock.millis() / 1000)
                    || !(data.get("user_id") instanceof String user) || !user.matches("[0-9]{1,64}"))
                throw new IllegalArgumentException();
            return user;
        }
    }
}
