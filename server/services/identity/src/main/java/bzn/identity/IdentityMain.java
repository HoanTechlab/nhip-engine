package bzn.identity;

import bzn.core.time.Clock;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.nats.client.Nats;
import io.nats.client.Options;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Tiến trình Identity độc lập, chạy OTP thử nghiệm qua hộp thư riêng của môi trường local. */
public final class IdentityMain {

    private IdentityMain() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 3 && "generate-key".equals(args[0])) {
            var key = new ECKeyGenerator(Curve.P_256).keyID(args[2]).generate();
            writePrivate(Path.of(args[1]), new JWKSet(key).toString(false));
            return;
        }
        if (args.length != 0) {
            throw new IllegalArgumentException("Tham số được hỗ trợ: generate-key FILE KID");
        }
        Path inbox = Path.of(required("OTP_INBOX"));
        if (!Files.isDirectory(inbox) || !Files.getPosixFilePermissions(inbox).equals(PosixFilePermissions.fromString("rwx------"))) {
            throw new IllegalArgumentException("Hộp thư OTP thử nghiệm cần một thư mục riêng với quyền 0700");
        }
        byte[] otpKey = HexFormat.of().parseHex(readSecret("OTP_KEY_FILE").strip());
        var keys = JWKSet.parse(readSecret("KEYS_FILE"));
        var config = new HikariConfig();
        config.setPoolName("identity");
        config.setJdbcUrl(required("DB_URL"));
        config.setUsername(required("DB_USER"));
        config.setPassword(readSecret("DB_PASSWORD_FILE").strip());
        config.setMaximumPoolSize(6);
        config.setConnectionTimeout(2000);
        config.addDataSourceProperty("connectTimeout", "2");
        config.addDataSourceProperty("socketTimeout", "5");

        Clock clock = Clock.system();
        var shutdown = new CountDownLatch(1);
        boolean standalone = Boolean.parseBoolean(get("STANDALONE", "false"));
        boolean passwordLogin = Boolean.parseBoolean(get("PASSWORD_LOGIN", "false"));
        String servers = get("NOTIFY_NATS_URLS", "");
        var bus = standalone ? (servers.isBlank() ? null : Nats.connectReconnectOnConnect(new Options.Builder()
                .servers(servers.split(",")).maxReconnects(-1).connectionName("identity-inbox").build()))
                : Nats.connect(new Options.Builder().servers(required("WALLET_NATS_URLS").split(","))
                        .maxReconnects(-1).connectionName("identity-wallet").build());
        try (var pool = new HikariDataSource(config);
                var scheduler = Executors.newScheduledThreadPool(2)) {
            var service = new IdentityService(pool, clock, (user, id, otp) -> deliver(inbox, user, id, otp),
                    otpKey, keys, required("ACTIVE_KID"), get("ISSUER", IdentityService.ISSUER),
                    get("AUDIENCE", IdentityService.AUDIENCE),
                    standalone ? user -> { } : new PlayerWalletClient(bus, required("WALLET_REGION")));
            int port = Integer.parseInt(get("PORT", "0"));
            boolean secure = !Boolean.parseBoolean(get("LOCAL_HTTP_COOKIE", "false"));
            var providers = new java.util.HashMap<String,OAuthProvider>();
            for (String name : java.util.List.of("google", "facebook")) {
                String file = name.toUpperCase(java.util.Locale.ROOT) + "_OAUTH_FILE";
                if (passwordLogin && !get(file, "").isBlank()) {
                    try {
                        providers.put(name, OAuthProvider.create(name, readSecret(file), required("ORIGIN"), clock));
                    } catch (Exception invalid) {
                        System.getLogger(IdentityMain.class.getName()).log(System.Logger.Level.WARNING,
                                "Tắt đăng nhập " + name + " do cấu hình chưa hợp lệ");
                    }
                }
            }
            if (passwordLogin && !get("PUSH_FILE", "").isBlank()) {
                try {
                    String node = required("PUSH_NODE");
                    String script = required("PUSH_SCRIPT");
                    if (!Files.isExecutable(Path.of(node)) || !Files.isReadable(Path.of(script)))
                        throw new IllegalArgumentException();
                    boolean mobile = !get("FIREBASE_FILE", "").isBlank();
                    if (mobile) readSecret("FIREBASE_FILE");
                    var devices = new PushDevices(new IdentityStore(pool), clock, readSecret("PUSH_FILE"), mobile);
                    service.notifications.enablePush(devices);
                    scheduler.scheduleWithFixedDelay(() -> devices.send(node, script), 1, 1, TimeUnit.SECONDS);
                } catch (Exception invalid) {
                    System.getLogger(IdentityMain.class.getName()).log(System.Logger.Level.WARNING,
                            "Tắt thông báo nền do cấu hình chưa hợp lệ");
                }
            }
            try (var relay = bus == null || !passwordLogin ? null
                         : new NotificationRelay(new IdentityStore(pool), service.notifications, bus, clock);
                    var http = new IdentityHttpServer(service, clock, port, required("ORIGIN"), secure,
                    Boolean.parseBoolean(get("ALLOW_GUESTS", "false")), passwordLogin, providers)) {
                if (relay != null) scheduler.scheduleWithFixedDelay(relay::publish, 0, 300, TimeUnit.MILLISECONDS);
                scheduler.scheduleWithFixedDelay(() -> purge(service), 1, 1, TimeUnit.MINUTES);
                Runtime.getRuntime().addShutdownHook(new Thread(shutdown::countDown, "identity-stop"));
                System.out.println("IDENTITY_READY port=" + http.port());
                shutdown.await();
            }
        } finally {
            if (bus != null) {
                bus.close();
            }
        }
    }

    private static void purge(IdentityService service) {
        try {
            service.purgeExpired();
            service.notifications.purge();
        } catch (IllegalStateException e) {
            System.getLogger(IdentityMain.class.getName()).log(System.Logger.Level.WARNING,
                    "Chưa thể dọn các phiên Identity hết hạn");
        }
    }

    private static void deliver(Path inbox, String username, java.util.UUID id, String otp) {
        try {
            writePrivate(inbox.resolve(id + ".otp"), username + "\n" + otp + "\n");
        } catch (IOException e) {
            throw new IllegalStateException("Chưa ghi được OTP vào hộp thư thử nghiệm", e);
        }
    }

    private static void writePrivate(Path path, String value) throws IOException {
        Set<OpenOption> options = Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try (var file = Files.newByteChannel(path, options,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
            ByteBuffer bytes = StandardCharsets.UTF_8.encode(value);
            while (bytes.hasRemaining()) {
                file.write(bytes);
            }
        }
    }

    private static String readSecret(String name) throws IOException {
        Path path = Path.of(required(name));
        var permissions = Files.getPosixFilePermissions(path);
        if (!Files.isRegularFile(path) || !PosixFilePermissions.fromString("rw-------").containsAll(permissions)) {
            throw new IllegalArgumentException("Tệp bí mật phải có quyền riêng " + name);
        }
        return Files.readString(path);
    }

    private static String required(String name) {
        String value = get(name, "");
        if (value.isBlank()) {
            throw new IllegalArgumentException("Thiếu cấu hình BZN_ID_" + name);
        }
        return value;
    }

    private static String get(String name, String defaultValue) {
        return System.getenv().getOrDefault("BZN_ID_" + name, defaultValue);
    }
}
