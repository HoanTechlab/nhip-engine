package bzn.cell;

import bzn.cluster.room.GameModule;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.ClassEntry;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.jar.JarFile;

/** Kiểm gói có nguồn tin cậy trước khi khởi tạo. Kiểm phụ thuộc trực tiếp, không cách ly mã lạ. */
final class RulePackage {
    private static final List<String> FORBIDDEN = List.of("java/net/", "javax/net/", "java/sql/", "javax/sql/",
            "bzn/wallet/", "bzn/cell/", "bzn/runtime/", "bzn/journal/", "org/postgresql/", "io/nats/", "io/netty/");

    private RulePackage() { }

    static String manual() {
        return HexFormat.of().formatHex(digest().digest("manual:1".getBytes(StandardCharsets.UTF_8)));
    }

    static String inspect(Class<? extends GameModule> provider) {
        try {
            var source = provider.getProtectionDomain().getCodeSource();
            if (source == null) {
                throw new IllegalArgumentException("Không xác định được nguồn gói luật");
            }
            var path = Path.of(source.getLocation().toURI());
            var hash = digest();
            if (Files.isDirectory(path)) {
                // Bản phát triển chưa đóng JAR. Đường dẫn tuyệt đối không tham gia mã băm.
                try (var entries = Files.walk(path)) {
                    for (var file : entries.filter(Files::isRegularFile).sorted().toList()) {
                        var name = path.relativize(file).toString().replace('\\', '/');
                        byte[] bytes = Files.readAllBytes(file);
                        if (name.endsWith(".class") && name.startsWith(provider.getPackageName().replace('.', '/') + "/")) {
                            check(bytes);
                        }
                        var key = name.getBytes(StandardCharsets.UTF_8);
                        hash.update(ByteBuffer.allocate(8).putInt(key.length).putInt(bytes.length).array());
                        hash.update(key);
                        hash.update(bytes);
                    }
                }
            } else {
                try (var jar = new JarFile(path.toFile())) {
                    for (var entry : jar.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
                        try (var data = jar.getInputStream(entry)) {
                            check(data.readAllBytes());
                        }
                    }
                }
                try (var input = Files.newInputStream(path)) {
                    byte[] buffer = new byte[16_384];
                    for (int n; (n = input.read(buffer)) != -1;) {
                        hash.update(buffer, 0, n);
                    }
                }
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } catch (URISyntaxException failure) {
            throw new IllegalArgumentException("Nguồn gói luật không hợp lệ", failure);
        }
    }

    static void check(byte[] bytes) {
        var model = ClassFile.of().parse(bytes);
        for (var entry : model.constantPool()) {
            if (entry instanceof ClassEntry type && FORBIDDEN.stream().anyMatch(type.asInternalName()::startsWith)) {
                throw new IllegalArgumentException("Luật truy cập trực tiếp tài nguyên ngoài engine " + type.asInternalName());
            }
        }
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
