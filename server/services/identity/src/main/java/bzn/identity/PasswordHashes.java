package bzn.identity;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

/** Định dạng PHC của Argon2id, với tham số lưu cùng bản băm. */
final class PasswordHashes {

    private static final int MEMORY_KIB = 19 * 1024;
    private static final int ITERATIONS = 2;
    private static final int LANES = 1;
    private static final String FORMAT = "$argon2id$v=19$m=" + MEMORY_KIB + ",t=" + ITERATIONS + ",p=" + LANES + "$";

    private final SecureRandom random;

    PasswordHashes(SecureRandom random) {
        this.random = random;
    }

    String hash(String password) {
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        Base64.Encoder encoder = Base64.getEncoder().withoutPadding();
        return FORMAT + encoder.encodeToString(salt) + "$" + encoder.encodeToString(derive(password, salt));
    }

    boolean matches(String password, String encoded) {
        if (!encoded.startsWith(FORMAT)) {
            throw new IllegalStateException("Định dạng mật khẩu không được hỗ trợ");
        }
        String[] components = encoded.substring(FORMAT.length()).split("\\$", -1);
        Base64.Decoder decoder = Base64.getDecoder();
        return MessageDigest.isEqual(derive(password, decoder.decode(components[0])), decoder.decode(components[1]));
    }

    private static byte[] derive(String password, byte[] salt) {
        Argon2Parameters params = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(MEMORY_KIB)
                .withIterations(ITERATIONS)
                .withParallelism(LANES)
                .withSalt(salt)
                .build();
        Argon2BytesGenerator generator = new Argon2BytesGenerator();
        generator.init(params);
        char[] chars = password.toCharArray();
        try {
            byte[] hash = new byte[32];
            generator.generateBytes(chars, hash);
            return hash;
        } finally {
            Arrays.fill(chars, '\0');
        }
    }
}
