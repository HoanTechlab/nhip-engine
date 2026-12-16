package bzn.cell;

import static java.nio.charset.StandardCharsets.UTF_8;

import bzn.protocol.client.v1alpha1.VoiceAccess;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Thông tin TURN REST chỉ cấp trong phản hồi trực tiếp. Không trả khóa dùng chung cho máy khách. */
final class VoiceRelay {
    private final List<String> urls;
    private final SecretKeySpec key;

    VoiceRelay(String addresses, String secret) {
        urls = List.of(addresses.split(",", -1));
        if (urls.size() > 6 || urls.stream().anyMatch(url ->
                !url.matches("turns?:[a-zA-Z0-9.-]+(:[0-9]{1,5})?(\\?transport=(tcp|udp))?"))
                || secret.length() < 32) {
            throw new IllegalArgumentException("Cấu hình chuyển tiếp thoại không hợp lệ");
        }
        key = new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA1");
    }

    static VoiceRelay configured() {
        String urls = System.getenv("BZN_VOICE_TURN_URLS");
        String file = System.getenv("BZN_VOICE_TURN_SECRET_FILE");
        if (urls == null && file == null) return null;
        if (urls == null || file == null) throw new IllegalArgumentException("Thiếu cấu hình TURN");
        try {
            return new VoiceRelay(urls, Files.readString(Path.of(file)).strip());
        } catch (IOException e) {
            throw new IllegalStateException("Không đọc được khóa TURN", e);
        }
    }

    void grant(VoiceAccess.Builder access, long now, long user) {
        String name = (now / 1000 + 3600) + ":" + user;
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(key);
            access.addAllUrls(urls).setUsername(name)
                    .setCredential(Base64.getEncoder().encodeToString(mac.doFinal(name.getBytes(UTF_8))));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
