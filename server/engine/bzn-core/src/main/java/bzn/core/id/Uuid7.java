package bzn.core.id;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/**
 * Tiện ích cho UUIDv7 (RFC 9562): 48 bit đầu là mili giây Unix, nên so sánh theo byte cũng là so sánh theo thời gian.
 * Sổ chống trùng phân vùng theo chính mã (ADR-0009), vì vậy mọi mã chống trùng, kể cả mã dẫn xuất, phải là UUIDv7.
 */
public final class Uuid7 {

    /** Thời điểm lớn nhất biểu diễn được bằng 48 bit. */
    public static final long MAX_MILLIS = (1L << 48) - 1;

    private Uuid7() {
    }

    public static boolean isV7(UUID id) {
        return id.version() == 7 && id.variant() == 2;
    }

    /** Mili giây Unix nằm trong mã. */
    public static long timestampMillis(UUID id) {
        requireV7(id);
        return id.getMostSignificantBits() >>> 16;
    }

    /** Mã nhỏ nhất có thời điểm {@code millis}: dùng làm cận dưới của phân vùng theo khoảng thời gian. */
    public static UUID lowerBound(long millis) {
        requireMillis(millis);
        return new UUID(millis << 16, 0L);
    }

    /**
     * Mã dẫn xuất tất định từ một mã gốc, ví dụ mã thưởng từ {@code transferId}.
     * Giữ nguyên 48 bit thời gian của mã gốc (cùng phân vùng), phần còn lại lấy từ SHA-256(mã gốc ‖ loại thao tác).
     */
    public static UUID derive(UUID base, String kind) {
        requireV7(base);
        if (kind == null || kind.isEmpty()) {
            throw new IllegalArgumentException("kind must not be empty");
        }
        byte[] hash = sha256(ByteBuffer.allocate(16)
                .putLong(base.getMostSignificantBits())
                .putLong(base.getLeastSignificantBits())
                .array(), kind.getBytes(StandardCharsets.UTF_8));
        ByteBuffer h = ByteBuffer.wrap(hash);
        long hi = h.getLong();
        long lo = h.getLong();
        long msb = (timestampMillis(base) << 16) | 0x7000L | (hi & 0x0FFFL);
        long lsb = (lo & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
        return new UUID(msb, lsb);
    }

    static UUID of(long millis, int randA, long randB) {
        requireMillis(millis);
        long msb = (millis << 16) | 0x7000L | (randA & 0x0FFFL);
        long lsb = (randB & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
        return new UUID(msb, lsb);
    }

    private static void requireV7(UUID id) {
        if (!isV7(id)) {
            throw new IllegalArgumentException("not a UUIDv7: " + id);
        }
    }

    private static void requireMillis(long millis) {
        if (millis < 0 || millis > MAX_MILLIS) {
            throw new IllegalArgumentException("timestamp out of 48-bit range: " + millis);
        }
    }

    private static byte[] sha256(byte[] a, byte[] b) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(a);
            md.update(b);
            return md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
