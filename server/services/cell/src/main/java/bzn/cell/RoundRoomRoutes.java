package bzn.cell;

import bzn.cluster.room.RoomHost;
import bzn.core.id.Uuid7;
import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.journal.JournalStore;
import bzn.journal.JournalUnavailableException;
import bzn.journal.RoomHead;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.RoomSnapshotResponse;
import bzn.protocol.client.v1alpha1.RoundBetRequest;
import bzn.protocol.client.v1alpha1.RoundBetResponse;
import bzn.protocol.client.v1alpha1.RoundOp;
import bzn.protocol.client.v1alpha1.RoundState;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.common.v1alpha1.Currency;
import bzn.protocol.common.v1alpha1.Error;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.runtime.RuntimeNode;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Một đầu nhận NATS cho phòng mẫu của ô cục bộ. PostgreSQL xác nhận chủ và thế hệ, actor xử lý trong hộp thư. */
public final class RoundRoomRoutes implements AutoCloseable {

    @FunctionalInterface
    public interface ReplyTo {
        void accept(RoomHost.Reply reply);
    }

    public static void reply(Object target, RoomHost.Reply reply) {
        ((ReplyTo) target).accept(reply);
    }

    private final Connection nats;
    private final JournalStore journal;
    private final long roomId;
    private final Map<String, RuntimeNode> nodes;
    private final Dispatcher dispatcher;

    public RoundRoomRoutes(Connection nats, JournalStore journal, long roomId, Map<String, RuntimeNode> nodes) {
        this(nats, journal, roomId, nodes, Subjects.roomIn(roomId));
    }

    /** Nhận lệnh ở tiến trình game node riêng, qua {@link RoundRoomRouter}. */
    public static RoundRoomRoutes forNode(Connection nats, JournalStore journal, long roomId, RuntimeNode node) {
        return new RoundRoomRoutes(nats, journal, roomId, Map.of(node.node(), node),
                RoundRoomRouter.nodeSubject(roomId, node.node()));
    }

    private RoundRoomRoutes(Connection nats, JournalStore journal, long roomId, Map<String, RuntimeNode> nodes,
                            String subject) {
        this.nats = nats;
        this.journal = journal;
        this.roomId = roomId;
        this.nodes = Map.copyOf(nodes);
        dispatcher = nats.createDispatcher(this::onRequest);
        dispatcher.subscribe(subject);
    }

    private void onRequest(Message message) {
        String inbox = message.getReplyTo();
        if (inbox == null) {
            return;
        }
        try {
            Envelope request = Envelope.parseFrom(message.getData());
            if (request.getRoom() != roomId || request.getFlags() != 0) {
                error(inbox, ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
                return;
            }
            long user = RequestUser.parse(message);
            int op = request.getOp();
            switch (op) {
                case RoundOp.ROUND_OP_BET_VALUE -> {
                    String joined = message.getHeaders().getFirst(NatsHeaders.JOINED_ROOM);
                    if (!Long.toUnsignedString(roomId).equals(joined)) {
                        error(inbox, ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                        return;
                    }
                    route(inbox, op, parseBet(request, user));
                }
                case SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE, SystemOp.SYSTEM_OP_ROOM_SNAPSHOT_VALUE ->
                    route(inbox, op, null);
                case SystemOp.SYSTEM_OP_ROOM_LEAVE_VALUE -> respond(inbox, Envelope.getDefaultInstance());
                default -> error(inbox, ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
            }
        } catch (InvalidProtocolBufferException | IllegalArgumentException e) {
            error(inbox, ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
        } catch (JournalUnavailableException e) {
            error(inbox, ErrorCode.ERROR_CODE_UNAVAILABLE);
        }
    }

    private static RoomHost.PlaceBet parseBet(Envelope request, long user) throws InvalidProtocolBufferException {
        RoundBetRequest bet = RoundBetRequest.parseFrom(request.getBody());
        UUID action = UUID.fromString(bet.getActionId());
        if (!Uuid7.isV7(action) || !action.toString().equalsIgnoreCase(bet.getActionId())
                || bet.getRound() <= 0 || bet.getAmount() <= 0
                || (bet.getCurrency() != Currency.CURRENCY_VIN && bet.getCurrency() != Currency.CURRENCY_XU)) {
            throw new IllegalArgumentException("invalid round bet");
        }
        return new RoomHost.PlaceBet(action, bet.getRound(), user, bet.getCurrencyValue(), bet.getAmount());
    }

    private void route(String inbox, int op, RoomHost.PlaceBet bet) {
        RoomHead head = journal.head(roomId).orElse(null);
        if (head == null) {
            error(inbox, ErrorCode.ERROR_CODE_NOT_FOUND);
            return;
        }
        RuntimeNode owner = head.ownerNode() == null ? null : nodes.get(head.ownerNode());
        if (owner == null) {
            error(inbox, ErrorCode.ERROR_CODE_ROOM_MOVED);
            return;
        }
        owner.route(roomId).orTimeout(2, TimeUnit.SECONDS).whenComplete((handle, failure) -> {
            if (failure != null) {
                error(inbox, ErrorCode.ERROR_CODE_UNAVAILABLE);
            } else if (handle.isEmpty()) {
                error(inbox, ErrorCode.ERROR_CODE_ROOM_MOVED);
            } else {
                handle.get().submit(host -> execute(inbox, op, bet, head.ownerEpoch(), host));
            }
        });
    }

    private void execute(String inbox, int op, RoomHost.PlaceBet bet, long ownerEpoch, RoomHost host) {
        if (host.phase() != RoomHost.Phase.SERVING || host.epoch() != ownerEpoch) {
            error(inbox, ErrorCode.ERROR_CODE_ROOM_MOVED);
            return;
        }
        switch (op) {
            case SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE -> respond(inbox, Envelope.getDefaultInstance());
            case SystemOp.SYSTEM_OP_ROOM_SNAPSHOT_VALUE -> {
                var state = RoundState.newBuilder()
                        .setRound(host.ledger().round())
                        .setBetsOpen(host.ledger().open())
                        .build();
                var snapshot = RoomSnapshotResponse.newBuilder()
                        .setRoomId(roomId)
                        .setVersion(host.lastSeq())
                        .setState(state.toByteString())
                        .build();
                respond(inbox, Envelope.newBuilder().setBody(snapshot.toByteString()).build());
            }
            case RoundOp.ROUND_OP_BET_VALUE ->
                host.placeBet(bet, (ReplyTo) reply -> respondToBet(inbox, (RoomHost.BetReply) reply));
            default -> error(inbox, ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
        }
    }

    private void respondToBet(String inbox, RoomHost.BetReply reply) {
        switch (reply.status()) {
            case HELD -> {
                var bet = RoundBetResponse.newBuilder().setTransferId(reply.transferId().toString()).build();
                respond(inbox, Envelope.newBuilder().setBody(bet.toByteString()).build());
            }
            case REJECTED -> error(inbox, ErrorCode.ERROR_CODE_INSUFFICIENT_FUNDS);
            case EXCLUDED, CLOSED -> error(inbox, ErrorCode.ERROR_CODE_PHASE_CLOSED);
            case MOVED -> error(inbox, ErrorCode.ERROR_CODE_ROOM_MOVED);
            case MISMATCH -> error(inbox, ErrorCode.ERROR_CODE_DUPLICATE_ACTION_MISMATCH);
            case INVALID -> error(inbox, ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
            case UNAVAILABLE -> error(inbox, ErrorCode.ERROR_CODE_UNAVAILABLE);
            case RATE_LIMITED -> error(inbox, ErrorCode.ERROR_CODE_RATE_LIMITED);
        }
    }

    private void error(String inbox, ErrorCode code) {
        respond(inbox, Envelope.newBuilder().setError(Error.newBuilder().setCode(code)).build());
    }

    private void respond(String inbox, Envelope reply) {
        nats.publish(inbox, reply.toByteArray());
    }

    @Override
    public void close() {
        nats.closeDispatcher(dispatcher);
    }
}
