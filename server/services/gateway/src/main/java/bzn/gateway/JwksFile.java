package bzn.gateway;

import com.nimbusds.jose.jwk.JWKSet;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.ParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Đọc tập khoá public ngoài luồng Netty; lỗi đọc hoặc kiểm tra giữ lại tập khoá đã nạp. */
final class JwksFile {

    private static final Logger log = LoggerFactory.getLogger(JwksFile.class);

    private final Path file;
    private String lastRead;

    JwksFile(Path file) {
        this.file = file;
    }

    JWKSet initial() throws IOException, ParseException {
        lastRead = Files.readString(file);
        return JWKSet.parse(lastRead);
    }

    void reload(Gateway gateway) {
        try {
            String value = Files.readString(file);
            if (!value.equals(lastRead)) {
                lastRead = value;
                var keys = JWKSet.parse(value);
                gateway.reloadKeys(keys);
                log.info("Đã nạp {} khoá xác thực", keys.getKeys().size());
            }
        } catch (IOException | ParseException | IllegalArgumentException e) {
            log.warn("Chưa nạp được tập khoá xác thực mới ({})", e.getClass().getSimpleName());
        }
    }
}
