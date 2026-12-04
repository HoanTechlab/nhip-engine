package bzn.gateway.support;

import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.RoomSnapshotResponse;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.common.v1alpha1.Error;
import bzn.protocol.common.v1alpha1.ErrorCode;
import com.google.protobuf.ByteString;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Phòng giả: trả lời {@code room.<id>.in} và phát {@code room.<id>.out}.
 * Op 2001: echo (trả lại body, ghi lại header); 2002: từ chối INSUFFICIENT_FUNDS; 2999: không trả lời (để hết giờ).
 */
public final class FakeRoom implements AutoCloseable {

    public static final int OP_ECHO = 2001;
    public static final int OP_REJECT = 2002;
    public static final int OP_EVENT = 2101;
    public static final int OP_SILENT = 2999;

    /** Một lệnh phòng nhận được kèm header NATS. */
    public record Received(long room, int op, String user, String session, String traceparent, ByteString body) {
    }

    private final Connection nats;
    private final Dispatcher dispatcher;
    private final ConcurrentHashMap<Long, AtomicLong> versions = new ConcurrentHashMap<>();
    public final List<Received> received = new CopyOnWriteArrayList<>();
    /** Tắt khi đo tải để không tốn bộ nhớ ghi từng lệnh. */
    public volatile boolean record = true;

    public FakeRoom(Connection nats) {
        this.nats = nats;
        this.dispatcher = nats.createDispatcher(this::onCommand);
        dispatcher.subscribe("room.*.in");
    }

    private void onCommand(Message m) {
        try {
            String[] parts = m.getSubject().split("\\.");
            long room = Long.parseUnsignedLong(parts[1]);
            Envelope req = Envelope.parseFrom(m.getData());
            var h = m.getHeaders();
            if (record) {
                received.add(new Received(room, req.getOp(), h.getFirst("bzn-user"), h.getFirst("bzn-session"),
                        h.getFirst("traceparent"), req.getBody()));
            }
            Envelope.Builder reply = Envelope.newBuilder().setOp(req.getOp());
            switch (req.getOp()) {
                case SystemOp.SYSTEM_OP_ROOM_SNAPSHOT_VALUE -> {
                    long v = version(room).get();
                    reply.setBody(RoomSnapshotResponse.newBuilder().setRoomId(room).setVersion(v)
                            .setState(ByteString.copyFrom("state-" + v, StandardCharsets.UTF_8)).build().toByteString());
                }
                case OP_ECHO -> reply.setBody(req.getBody());
                case OP_REJECT -> reply.setError(Error.newBuilder().setCode(ErrorCode.ERROR_CODE_INSUFFICIENT_FUNDS));
                case OP_SILENT -> {
                    return;
                }
                default -> { /* JOIN/LEAVE và op khác: trả lời rỗng */ }
            }
            nats.publish(m.getReplyTo(), reply.build().toByteArray());
        } catch (com.google.protobuf.InvalidProtocolBufferException e) {
            throw new IllegalStateException(e);
        }
    }

    private AtomicLong version(long room) {
        return versions.computeIfAbsent(room, r -> new AtomicLong());
    }

    public long version(long room, boolean unused) {
        return version(room).get();
    }

    /** Phát một sự kiện phòng; tăng phiên bản trạng thái phòng. Trả phiên bản mới. */
    public long publishEvent(long room, ByteString body) {
        long v = version(room).incrementAndGet();
        nats.publish("room." + room + ".out",
                Envelope.newBuilder().setOp(OP_EVENT).setRoom(room).setBody(body).build().toByteArray());
        return v;
    }

    @Override
    public void close() {
        nats.closeDispatcher(dispatcher);
    }
}
