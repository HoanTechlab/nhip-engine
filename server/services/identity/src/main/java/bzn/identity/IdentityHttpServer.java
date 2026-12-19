package bzn.identity;

import bzn.core.time.Clock;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** API cùng origin, chỉ nghe loopback. Proxy TLS phục vụ HTTPS cùng ứng dụng web. */
public final class IdentityHttpServer implements AutoCloseable {

    static final String REFRESH_COOKIE = "bzn_refresh";
    private static final int MAX_REQUEST_BYTES = 16 * 1024;
    private static final String PREFIX = "/identity";
    private static final System.Logger LOG = System.getLogger(IdentityHttpServer.class.getName());

    private final IdentityService identity;
    private final Clock clock;
    private final String allowedOrigin;
    private final boolean secureCookie;
    private final boolean guests;
    private final boolean passwordLogin;
    private final OAuthFlow oauth;
    private static final String BROWSER = "bzn_oauth";
    private final HttpServer server;
    private final ThreadPoolExecutor executor;

    public IdentityHttpServer(IdentityService identity, Clock clock, int port, String allowedOrigin, boolean secureCookie)
            throws IOException {
        this(identity, clock, port, allowedOrigin, secureCookie, false);
    }

    public IdentityHttpServer(IdentityService identity, Clock clock, int port, String allowedOrigin,
                              boolean secureCookie, boolean guests) throws IOException {
        this(identity, clock, port, allowedOrigin, secureCookie, guests, false);
    }

    IdentityHttpServer(IdentityService identity, Clock clock, int port, String allowedOrigin,
                       boolean secureCookie, boolean guests, boolean passwordLogin) throws IOException {
        this(identity, clock, port, allowedOrigin, secureCookie, guests, passwordLogin, Map.of());
    }

    IdentityHttpServer(IdentityService identity, Clock clock, int port, String allowedOrigin,
                       boolean secureCookie, boolean guests, boolean passwordLogin, Map<String,OAuthProvider> providers)
            throws IOException {
        this.oauth = identity.oauth(providers);
        this.passwordLogin = passwordLogin;
        this.guests = guests;
        validateOrigin(allowedOrigin, secureCookie);
        this.identity = identity;
        this.clock = clock;
        this.allowedOrigin = allowedOrigin;
        this.secureCookie = secureCookie;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 64);
        this.executor = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32),
                Thread.ofPlatform().name("identity-http-", 0).factory());
        server.createContext(PREFIX, this::handle);
        server.setExecutor(executor);
        server.start();
    }

    private static void validateOrigin(String value, boolean secureCookie) {
        URI origin = URI.create(value);
        if (!value.equals(origin.getScheme() + "://" + origin.getRawAuthority()) || origin.getHost() == null
                || origin.getUserInfo() != null) {
            throw new IllegalArgumentException("Origin chỉ gồm scheme, host và port");
        }
        if (!"https".equals(origin.getScheme()) && (secureCookie || !"http".equals(origin.getScheme())
                || !List.of("127.0.0.1", "localhost", "[::1]").contains(origin.getHost()))) {
            throw new IllegalArgumentException("Origin HTTP chỉ dùng được ở loopback với cookie thử nghiệm");
        }
    }

    public int port() {
        return server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            try {
                route(exchange);
            } catch (IdentityService.Rejected e) {
                int status = switch (e.reason()) {
                    case INVALID_INPUT -> 400;
                    case INVALID_RECOVERY -> 401;
                    case OAUTH_EXPIRED -> 410;
                    case PROVIDER_DISABLED -> 404;
                    case RECENT_LOGIN_REQUIRED, PASSWORD_REQUIRED -> 403;
                    case ACCOUNT_CHANGED, ALREADY_SIGNED_IN, LINK_CONFLICT -> 409;
                    case INVALID_CREDENTIALS, INVALID_OTP, INVALID_REFRESH -> 401;
                    case ACCOUNT_EXISTS -> 409;
                    case OTP_THROTTLED, LOGIN_THROTTLED -> 429;
                };
                if (e.reason() == IdentityService.Error.INVALID_REFRESH
                        && !exchange.getRequestURI().getPath().equals(PREFIX + "/account/notifications")) {
                    setCookie(exchange, "", 0);
                }
                if (e.reason() == IdentityService.Error.OTP_THROTTLED) {
                    exchange.getResponseHeaders().set("Retry-After", Long.toString(IdentityService.OTP_COOLDOWN / 1000));
                } else if (e.reason() == IdentityService.Error.LOGIN_THROTTLED) {
                    exchange.getResponseHeaders().set("Retry-After", "60");
                }
                json(exchange, status, Map.of("error", e.reason().name()));
            } catch (ParseException | IllegalArgumentException e) {
                json(exchange, 400, Map.of("error", "INVALID_INPUT"));
            } catch (IllegalStateException e) {
                // Không đưa tham số truy vấn, khoá, cookie hoặc thông tin DB vào log.
                LOG.log(System.Logger.Level.WARNING, "Yêu cầu Identity gặp lỗi nội bộ");
                json(exchange, 503, Map.of("error", "UNAVAILABLE"));
            }
        }
    }

    private void route(HttpExchange exchange) throws IOException, ParseException {
        URI uri = exchange.getRequestURI();
        String path = uri.getRawPath();
        if (passwordLogin && (path.equals(OAuthProvider.path("google")) || path.equals(OAuthProvider.path("facebook")))) {
            if (allowMethod(exchange, "GET")) callback(exchange, path.split("/")[3]);
            return;
        }
        if (uri.getRawQuery() != null) {
            json(exchange, 400, Map.of("error", "INVALID_INPUT"));
            return;
        }
        switch (path) {
            case PREFIX + "/health" -> {
                if (allowMethod(exchange, "GET")) {
                    boolean ready = identity.ready();
                    json(exchange, ready ? 200 : 503, Map.of("ready", ready));
                }
            }
            case PREFIX + "/jwks" -> {
                if (allowMethod(exchange, "GET")) {
                    json(exchange, 200, identity.publicKeys().toJSONObject());
                }
            }
            case PREFIX + "/guest" -> {
                if (guests) authenticate(exchange, path);
                else json(exchange, 404, Map.of("error", "NOT_FOUND"));
            }
            case PREFIX + "/account/register", PREFIX + "/account/login", PREFIX + "/account/session",
                 PREFIX + "/account/status", PREFIX + "/account/nickname", PREFIX + "/account/password",
                 PREFIX + "/account/recovery", PREFIX + "/account/reset", PREFIX + "/account/logout-others",
                 PREFIX + "/account/oauth/start", PREFIX + "/account/oauth/finish", PREFIX + "/account/oauth/cancel",
                 PREFIX + "/account/providers", PREFIX + "/account/unlink", PREFIX + "/account/notifications" -> {
                if (passwordLogin) authenticate(exchange, path);
                else json(exchange, 404, Map.of("error", "NOT_FOUND"));
            }
            case PREFIX + "/register", PREFIX + "/login", PREFIX + "/verify" -> {
                if (!passwordLogin) authenticate(exchange, path);
                else json(exchange, 404, Map.of("error", "NOT_FOUND"));
            }
            case PREFIX + "/refresh", PREFIX + "/logout" -> authenticate(exchange, path);
            default -> json(exchange, 404, Map.of("error", "NOT_FOUND"));
        }
    }

    private void authenticate(HttpExchange exchange, String path) throws IOException, ParseException {
        if (!allowMethod(exchange, "POST")) {
            return;
        }
        List<String> origins = exchange.getRequestHeaders().get("Origin");
        if ((passwordLogin && origins == null) || (origins != null && !origins.equals(List.of(allowedOrigin)))
                || "cross-site".equals(exchange.getRequestHeaders().getFirst("Sec-Fetch-Site"))) {
            json(exchange, 403, Map.of("error", "ORIGIN_DENIED"));
            return;
        }
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !"application/json".equalsIgnoreCase(type.split(";", 2)[0].strip())) {
            json(exchange, 415, Map.of("error", "JSON_REQUIRED"));
            return;
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_REQUEST_BYTES + 1);
        if (bytes.length > MAX_REQUEST_BYTES) {
            json(exchange, 413, Map.of("error", "REQUEST_TOO_LARGE"));
            return;
        }
        Map<String, Object> data = JSONObjectUtils.parse(new String(bytes, StandardCharsets.UTF_8));
        switch (path) {
            case PREFIX + "/guest" -> {
                if (!data.isEmpty()) throw new IllegalArgumentException();
                var guest = identity.guest();
                json(exchange, 200, Map.of("accessToken", guest.accessToken(),
                        "accessExpiresAtMs", guest.accessExpiresAtMs()));
            }
            case PREFIX + "/register" -> challenge(exchange,
                    identity.register(string(data, "username"), string(data, "password")));
            case PREFIX + "/login" -> challenge(exchange,
                    identity.login(string(data, "username"), string(data, "password")));
            case PREFIX + "/verify" -> grant(exchange,
                    identity.verify(UUID.fromString(string(data, "challengeId")), string(data, "code")));
            case PREFIX + "/account/register" -> grant(exchange,
                    identity.registerWithPassword(string(data, "username"), string(data, "password"),
                            data.containsKey("nickname") ? string(data, "nickname") : ""));
            case PREFIX + "/account/login" -> grant(exchange,
                    identity.loginWithPassword(string(data, "username"), string(data, "password")));
            case PREFIX + "/account/session" -> {
                var profile = identity.currentProfile(refreshCookie(exchange));
                json(exchange, 200, profile == null ? Map.of("signedIn", false)
                        : Map.of("signedIn", true, "account", account(profile)));
            }
            case PREFIX + "/account/providers" -> json(exchange, 200, Map.of("providers", oauth.enabled()));
            case PREFIX + "/account/notifications" -> json(exchange, 200,
                    identity.notifications.command(refreshCookie(exchange), data));
            case PREFIX + "/account/status" -> {
                var status = identity.players.status(refreshCookie(exchange));
                json(exchange, 200, Map.of("hasPassword", status.hasPassword(), "canSetPassword", status.canSetPassword(),
                        "linked", status.linked(), "sessions", status.sessions(), "hasRecovery", status.hasRecovery()));
            }
            case PREFIX + "/account/nickname" -> json(exchange, 200, Map.of("account",
                    account(identity.players.rename(refreshCookie(exchange), string(data, "nickname")))));
            case PREFIX + "/account/password" -> grant(exchange, identity.players.password(
                    refreshCookie(exchange), string(data, "currentPassword"), string(data, "password")));
            case PREFIX + "/account/recovery" -> json(exchange, 200, Map.of("recoveryCode",
                    identity.players.recovery(refreshCookie(exchange), string(data, "currentPassword"))));
            case PREFIX + "/account/reset" -> {
                identity.players.reset(string(data, "username"), string(data, "recoveryCode"), string(data, "password"));
                exchange.sendResponseHeaders(204, -1);
            }
            case PREFIX + "/account/logout-others" -> {
                identity.players.logoutOthers(refreshCookie(exchange));
                exchange.sendResponseHeaders(204, -1);
            }
            case PREFIX + "/account/unlink" -> {
                identity.players.unlink(refreshCookie(exchange), string(data, "provider"), string(data, "currentPassword"));
                exchange.sendResponseHeaders(204, -1);
            }
            case PREFIX + "/account/oauth/start" -> {
                String action = string(data, "action");
                if (!"login".equals(action) && !"link".equals(action)) throw new IllegalArgumentException();
                var start = oauth.start(string(data, "provider"), action.equals("link"), refreshCookie(exchange),
                        action.equals("link") ? string(data, "currentPassword") : "");
                browserCookie(exchange, start.browser());
                json(exchange, 200, Map.of("url", start.url()));
            }
            case PREFIX + "/account/oauth/cancel" -> {
                oauth.cancel(cookie(exchange, BROWSER));
                browserCookie(exchange, null);
                exchange.sendResponseHeaders(204, -1);
            }
            case PREFIX + "/account/oauth/finish" -> {
                boolean create = "create".equals(data.get("action"));
                var result = oauth.finish(cookie(exchange, BROWSER), refreshCookie(exchange), create,
                        create ? string(data, "nickname") : "");
                if (result.linked() || result.grant() != null) browserCookie(exchange, null);
                if (result.grant() != null) grant(exchange, result.grant());
                else json(exchange, 200, Map.of("provider", result.provider(), "linked", result.linked()));
            }
            case PREFIX + "/refresh" -> grant(exchange, identity.refresh(refreshCookie(exchange), passwordLogin));
            case PREFIX + "/logout" -> {
                identity.logout(refreshCookie(exchange));
                if (passwordLogin) {
                    oauth.cancel(cookie(exchange, BROWSER));
                    browserCookie(exchange, null);
                }
                setCookie(exchange, "", 0);
                exchange.sendResponseHeaders(204, -1);
            }
            default -> throw new IllegalStateException("Đường dẫn Identity chưa được nối");
        }
    }

    private static String string(Map<String, Object> body, String name) {
        if (body.get(name) instanceof String value) {
            return value;
        }
        throw new IllegalArgumentException("Thiếu trường " + name);
    }

    private void browserCookie(HttpExchange exchange, String value) {
        exchange.getResponseHeaders().add("Set-Cookie", BROWSER + "=" + (value == null ? "" : value)
                + "; Path=" + PREFIX + "; Max-Age=" + (value == null ? 0 : OAuthFlow.TTL_SECONDS)
                + "; HttpOnly; SameSite=Lax" + (secureCookie ? "; Secure" : ""));
    }

    private void callback(HttpExchange exchange, String provider) throws IOException {
        String next = "oauth-failed";
        try {
            var values = new java.util.HashMap<String,String>();
            var raw = exchange.getRequestURI().getRawQuery();
            if (raw == null || raw.length() > 8192) throw new IllegalArgumentException();
            for (var pair : raw.split("&")) {
                var parts = pair.split("=", 2);
                if (parts.length != 2) throw new IllegalArgumentException();
                String key = java.net.URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
                String value = java.net.URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
                if (values.putIfAbsent(key, value) != null) throw new IllegalArgumentException();
            }
            boolean cancelled = values.containsKey("error");
            if (cancelled == values.containsKey("code")) throw new IllegalArgumentException();
            String proof = oauth.callback(provider, cookie(exchange, BROWSER), values.get("state"), values.get("code"));
            browserCookie(exchange, proof);
            next = cancelled ? "oauth-cancelled" : "oauth";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception invalid) {
            // Không ghi tham số callback, bí mật đổi mã hoặc phản hồi của nhà cung cấp.
            LOG.log(System.Logger.Level.WARNING, "Không hoàn tất xác minh " + provider);
        }
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        exchange.getResponseHeaders().set("Location", "/#" + next);
        exchange.sendResponseHeaders(303, -1);
    }

    private static String refreshCookie(HttpExchange exchange) {
        return cookie(exchange, REFRESH_COOKIE);
    }

    private static String cookie(HttpExchange exchange, String name) {
        String token = null;
        for (String header : exchange.getRequestHeaders().getOrDefault("Cookie", List.of())) {
            for (String cookie : header.split(";")) {
                String field = cookie.strip();
                if (field.startsWith(name + "=")) {
                    if (token != null) {
                        throw new IllegalArgumentException("Nhiều cookie phiên");
                    }
                    token = field.substring(name.length() + 1);
                }
            }
        }
        return token;
    }

    private static void challenge(HttpExchange exchange, IdentityService.Attempt attempt) throws IOException {
        json(exchange, 202, Map.of("challengeId", attempt.challengeId().toString(), "expiresIn", attempt.expiresInSeconds()));
    }

    private static Map<String, String> account(IdentityService.Profile profile) {
        return Map.of("userId", profile.userId(), "username", profile.username(), "nickname", profile.nickname());
    }

    private void grant(HttpExchange exchange, IdentityService.Grant grant) throws IOException {
        setCookie(exchange, grant.refreshToken(), Math.max(0, (grant.refreshExpiresAtMs() - clock.millis()) / 1000));
        var body = new java.util.HashMap<String, Object>();
        body.put("accessToken", grant.accessToken());
        body.put("accessExpiresAtMs", grant.accessExpiresAtMs());
        if (grant.account() != null) body.put("account", account(grant.account()));
        json(exchange, 200, body);
    }

    private void setCookie(HttpExchange exchange, String value, long ageSeconds) {
        exchange.getResponseHeaders().add("Set-Cookie", REFRESH_COOKIE + "=" + value + "; Path=" + PREFIX
                + "; Max-Age=" + ageSeconds + "; HttpOnly; SameSite=Strict" + (secureCookie ? "; Secure" : ""));
    }

    private static boolean allowMethod(HttpExchange exchange, String method) throws IOException {
        if (method.equals(exchange.getRequestMethod().toUpperCase(Locale.ROOT))) {
            return true;
        }
        exchange.getResponseHeaders().set("Allow", method);
        json(exchange, 405, Map.of("error", "METHOD_NOT_ALLOWED"));
        return false;
    }

    private static void json(HttpExchange exchange, int status, Map<String, Object> data) throws IOException {
        byte[] bytes = JSONObjectUtils.toJSONString(data).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        server.stop(1);
        executor.shutdownNow();
    }
}
