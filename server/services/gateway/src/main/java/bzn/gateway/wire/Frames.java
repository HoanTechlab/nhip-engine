package bzn.gateway.wire;

import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.common.v1alpha1.Error;
import bzn.protocol.common.v1alpha1.ErrorCode;
import com.google.protobuf.ByteString;
import com.google.protobuf.MessageLite;

/** Dựng và biến đổi khung {@link Envelope} gửi cho client. */
public final class Frames {

    public static final int PROTOCOL_VERSION = 2;

    /** Trường vắng trong V1 cũ. Luôn chọn bản chung cao nhất, 0 nếu không có. */
    public static int negotiate(int min, int max) {
        long low = min == 0 ? 1 : Integer.toUnsignedLong(min);
        long high = max == 0 ? low : Integer.toUnsignedLong(max);
        return low <= high && low <= PROTOCOL_VERSION ? (int) Math.min(high, PROTOCOL_VERSION) : 0;
    }

    // Trường seq của Envelope là số 3, kiểu varint: tag = (3 << 3) | 0.
    private static final int SEQ_TAG = 0x18;

    private Frames() {
    }

    /**
     * Gắn seq vào khung đã mã hoá bằng cách ghép trường 3 lên đầu. Protobuf không đòi thứ tự trường, nên khung vẫn
     * hợp lệ; cách này tránh dựng lại Envelope cho từng session khi một sự kiện phòng nhân ra nhiều người.
     * {@code base} phải là khung chưa có trường seq (xem {@link #stripSeq}).
     */
    public static byte[] withSeq(byte[] base, long seq) {
        int varintLen = 1;
        for (long v = seq >>> 7; v != 0; v >>>= 7) {
            varintLen++;
        }
        byte[] out = new byte[1 + varintLen + base.length];
        out[0] = SEQ_TAG;
        long v = seq;
        int i = 1;
        while ((v & ~0x7FL) != 0) {
            out[i++] = (byte) ((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out[i++] = (byte) v;
        System.arraycopy(base, 0, out, i, base.length);
        return out;
    }

    /** Xoá seq do bên phát đặt (nếu có); seq của sự kiện luôn do gateway cấp. */
    public static byte[] stripSeq(Envelope e) {
        return (e.getSeq() == 0 ? e : e.toBuilder().clearSeq().build()).toByteArray();
    }

    public static Envelope error(int op, long rid, long room, ErrorCode code, String message, int retryAfterMs) {
        return Envelope.newBuilder()
                .setOp(op)
                .setRid(rid)
                .setRoom(room)
                .setError(Error.newBuilder().setCode(code).setMessage(message).setRetryAfterMs(retryAfterMs))
                .build();
    }

    public static Envelope response(int op, long rid, long room, MessageLite body) {
        return Envelope.newBuilder()
                .setOp(op)
                .setRid(rid)
                .setRoom(room)
                .setBody(body.toByteString())
                .build();
    }

    public static Envelope response(int op, long rid, long room, ByteString body) {
        return Envelope.newBuilder().setOp(op).setRid(rid).setRoom(room).setBody(body).build();
    }
}
