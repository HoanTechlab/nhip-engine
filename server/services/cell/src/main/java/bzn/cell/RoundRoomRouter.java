package bzn.cell;

import bzn.gateway.bus.Subjects;
import bzn.journal.JournalStore;
import bzn.journal.JournalUnavailableException;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.common.v1alpha1.Error;
import bzn.protocol.common.v1alpha1.ErrorCode;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.function.BooleanSupplier;

/** Chuyển câu hỏi từ gateway tới tiến trình đang sở hữu phòng. Node trả lời thẳng vào inbox của gateway. */
public final class RoundRoomRouter implements AutoCloseable {

    static final String QUEUE = "round-room-router";
    private final Connection nats;
    private final JournalStore journal;
    private final long roomId;
    private final Dispatcher dispatcher;
    private final BooleanSupplier regionAvailable;

    public RoundRoomRouter(Connection nats, JournalStore journal, long roomId) {
        this(nats, journal, roomId, () -> true);
    }

    RoundRoomRouter(Connection nats, JournalStore journal, long roomId, BooleanSupplier regionAvailable) {
        this.regionAvailable = regionAvailable;
        this.nats = nats;
        this.journal = journal;
        this.roomId = roomId;
        this.dispatcher = nats.createDispatcher(this::route);
        dispatcher.subscribe(Subjects.roomIn(roomId), QUEUE);
    }

    static String nodeSubject(long roomId, String node) {
        String id = Base64.getUrlEncoder().withoutPadding().encodeToString(node.getBytes(StandardCharsets.UTF_8));
        return "room." + Long.toUnsignedString(roomId) + ".node." + id + ".in";
    }

    private void route(Message request) {
        String inbox = request.getReplyTo();
        if (inbox == null) {
            return;
        }
        if (!regionAvailable.getAsBoolean()) {
            error(inbox, ErrorCode.ERROR_CODE_UNAVAILABLE);
            return;
        }
        try {
            var head = journal.head(roomId).orElse(null);
            if (head == null) {
                error(inbox, ErrorCode.ERROR_CODE_NOT_FOUND);
            } else if (head.ownerNode() == null) {
                error(inbox, ErrorCode.ERROR_CODE_ROOM_MOVED);
            } else {
                nats.publish(nodeSubject(roomId, head.ownerNode()), inbox, request.getHeaders(), request.getData());
            }
        } catch (JournalUnavailableException e) {
            error(inbox, ErrorCode.ERROR_CODE_UNAVAILABLE);
        }
    }

    private void error(String inbox, ErrorCode code) {
        var response = Envelope.newBuilder().setError(Error.newBuilder().setCode(code)).build();
        nats.publish(inbox, response.toByteArray());
    }

    @Override
    public void close() {
        nats.closeDispatcher(dispatcher);
    }
}
