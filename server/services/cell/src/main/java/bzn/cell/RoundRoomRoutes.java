package bzn.cell;

import bzn.cluster.room.RoomHost;
import bzn.core.id.Uuid7;
import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.journal.JournalStore;
import bzn.journal.JournalUnavailableException;
import bzn.journal.RoomHead;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.InstantOp;
import bzn.protocol.client.v1alpha1.InstantReceipt;
import bzn.protocol.client.v1alpha1.RoomMembership;
import bzn.protocol.client.v1alpha1.RoomSnapshotResponse;
import bzn.protocol.client.v1alpha1.RoundAction;
import bzn.protocol.client.v1alpha1.RoundBetResponse;
import bzn.protocol.client.v1alpha1.RoundOp;
import bzn.protocol.client.v1alpha1.RoundView;
import bzn.protocol.client.v1alpha1.SpinRequest;
import bzn.protocol.client.v1alpha1.StateCommand;
import bzn.protocol.client.v1alpha1.StateOp;
import bzn.protocol.client.v1alpha1.StateReceipt;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.common.v1alpha1.Currency;
import bzn.protocol.common.v1alpha1.Error;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.runtime.RuntimeNode;
import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Định tuyến lệnh vào hộp thư của phòng sau khi PostgreSQL xác nhận chủ và thế hệ. */
public final class RoundRoomRoutes implements AutoCloseable {

    @FunctionalInterface
    public interface ReplyTo {
        void accept(RoomHost.Reply reply);
    }

    public static void reply(Object target, RoomHost.Reply reply) {
        ((ReplyTo) target).accept(reply);
    }

    private static final System.Logger LOG = System.getLogger(RoundRoomRoutes.class.getName());

    private final Connection nats;
    private final JournalStore journal;
    private final long roomId;
    private final Map<String, RuntimeNode> nodes;
    private final Dispatcher dispatcher;
    private final MatchLoop matches;
    // Một suất bao gồm cả tra chủ và chờ trong hộp thư. Phản hồi ví và phục hồi không tranh suất này.
    private final Semaphore admission = new Semaphore(256);

    public RoundRoomRoutes(Connection nats, JournalStore journal, long roomId, Map<String, RuntimeNode> nodes) {
        this(nats, journal, roomId, nodes, Subjects.roomIn(roomId), null);
    }

    /** Nhận lệnh ở tiến trình game node riêng, qua {@link RoundRoomRouter}. */
    public static RoundRoomRoutes forNode(Connection nats, JournalStore journal, long roomId, RuntimeNode node) {
        return new RoundRoomRoutes(nats, journal, roomId, Map.of(node.node(), node),
                RoundRoomRouter.nodeSubject(roomId, node.node()), null);
    }

    static RoundRoomRoutes local(Connection nats, JournalStore journal, long roomId, RuntimeNode node, MatchLoop matches) {
        return new RoundRoomRoutes(nats, journal, roomId, Map.of(node.node(), node), null, matches);
    }

    private RoundRoomRoutes(Connection nats, JournalStore journal, long roomId, Map<String, RuntimeNode> nodes,
                            String subject, MatchLoop matches) {
        this.matches = matches;
        this.nats = nats;
        this.journal = journal;
        this.roomId = roomId;
        this.nodes = Map.copyOf(nodes);
        dispatcher = subject == null ? null : nats.createDispatcher(message -> onRequest(message, null));
        if (dispatcher != null) dispatcher.subscribe(subject);
    }

    void onRequest(Message message, JournalStore.Access observed) {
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
            if (op == RoundOp.ROUND_OP_BET_VALUE || op == InstantOp.INSTANT_OP_SPIN_VALUE
                    || op == InstantOp.INSTANT_OP_SPIN_WITH_PARAMETERS_VALUE || op == StateOp.STATE_OP_COMMAND_VALUE) {
                if (!Long.toUnsignedString(roomId).equals(message.getHeaders().getFirst(NatsHeaders.JOINED_ROOM))) {
                    error(inbox, ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                    return;
                }
                requireSingleActionId(request.getBody());
            }
            var access = observed != null ? observed : journal.access(roomId, user, RequestUser.issued(message));
            if (bzn.core.id.GuestIds.isGuest(user) && access.membership() == null) {
                error(inbox, ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                return;
            }
            if (op == SystemOp.SYSTEM_OP_LIVE_INPUT_VALUE) {
                var failure = matches == null ? ErrorCode.ERROR_CODE_PERMISSION_DENIED
                        : matches.offer(message, request, access, user);
                if (failure != null) error(inbox, failure);
                return;
            }
            if (access.membership() != null && op != SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE
                    && op != SystemOp.SYSTEM_OP_ROOM_LEAVE_VALUE
                    && (op != SystemOp.SYSTEM_OP_ROOM_SNAPSHOT_VALUE ||
                    !access.membership().toString().equals(message.getHeaders().getFirst(NatsHeaders.MEMBERSHIP)))) {
                // Phòng quản lý trận có lệnh riêng gắn mã trận. Không cho đi vòng qua lệnh trạng thái cũ.
                error(inbox, ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                return;
            }
            switch (op) {
                case StateOp.STATE_OP_COMMAND_VALUE -> {
                    var cmd = StateCommand.parseFrom(request.getBody());
                    UUID action = actionId(cmd.getActionId());
                    route(inbox, op, access, host -> host.command(action, user, cmd.getExpectedVersion(), cmd.getCommand(),
                            cmd.getPayload().toByteArray(), (ReplyTo) r -> respondToCommand(inbox, (RoomHost.CommandReply) r)));
                }
                case RoundOp.ROUND_OP_BET_VALUE -> {
                    var bet = parseBet(request, user);
                    route(inbox, op, access, host -> host.placeBet(bet, (ReplyTo) reply -> respondToBet(inbox, (RoomHost.BetReply) reply)));
                }
                case InstantOp.INSTANT_OP_SPIN_VALUE, InstantOp.INSTANT_OP_SPIN_WITH_PARAMETERS_VALUE -> {
                    var spin = parseSpin(request, user);
                    route(inbox, op, access, host -> host.playSpin(spin, (ReplyTo) reply -> respondToSpin(inbox, (RoomHost.SpinReply) reply)));
                }
                case SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE -> route(inbox, op, access, host -> {
                    var result = Envelope.newBuilder();
                    if (access.membership() != null) result.setBody(RoomMembership.newBuilder()
                            .setMembershipId(access.membership().toString()).build().toByteString());
                    respond(inbox, result.build());
                });
                case SystemOp.SYSTEM_OP_ROOM_SNAPSHOT_VALUE -> route(inbox, op, access, host -> {
                    if (host.hasPrivateView() && !Long.toUnsignedString(roomId)
                            .equals(message.getHeaders().getFirst(NatsHeaders.JOINED_ROOM))) {
                        error(inbox, ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                        return;
                    }
                    if (access.membership() != null) {
                        var view = RoomSnapshotResponse.newBuilder().setRoomId(roomId).build();
                        respond(inbox, Envelope.newBuilder().setBody(view.toByteString()).build());
                    } else snapshot(inbox, host, user);
                });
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
        var bet = RoundAction.parseFrom(request.getBody());
        validateMoneyRequest(bet.getCurrency(), bet.getAmount());
        if (bet.getRound() <= 0) {
            throw new IllegalArgumentException("invalid round number");
        }
        return new RoomHost.PlaceBet(actionId(bet.getActionId()), bet.getRound(), user, bet.getCurrencyValue(),
                bet.getAmount(), bet.getSelection());
    }

    private static RoomHost.PlaySpin parseSpin(Envelope request, long user) throws InvalidProtocolBufferException {
        var spin = SpinRequest.parseFrom(request.getBody());
        validateMoneyRequest(spin.getCurrency(), spin.getAmount());
        boolean withParameters = request.getOp() == InstantOp.INSTANT_OP_SPIN_WITH_PARAMETERS_VALUE;
        if (withParameters == spin.getParameters().isEmpty()) {
            throw new IllegalArgumentException("Mã lệnh không khớp tham số lượt");
        }
        return new RoomHost.PlaySpin(actionId(spin.getActionId()), user, spin.getCurrencyValue(), spin.getAmount(),
                spin.getParameters().toByteArray());
    }

    // Protobuf mặc định lấy giá trị cuối nếu trường đơn lặp. Cả ba lệnh dùng trường 1 cho action_id.
    static void requireSingleActionId(ByteString body) {
        var in = body.newCodedInput();
        boolean seen = false;
        try {
            for (int tag; (tag = in.readTag()) != 0;) {
                if ((tag >>> 3) == 1) {
                    if (seen || tag != 10) {
                        throw new IllegalArgumentException("ambiguous action ID");
                    }
                    seen = true;
                }
                if (!in.skipField(tag)) {
                    throw new IllegalArgumentException("unexpected group end");
                }
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("invalid action body", e);
        }
        if (!seen) {
            throw new IllegalArgumentException("missing action ID");
        }
    }

    private static UUID actionId(String text) {
        UUID action = UUID.fromString(text);
        if (!Uuid7.isV7(action) || !action.toString().equalsIgnoreCase(text)) {
            throw new IllegalArgumentException("invalid action ID");
        }
        return action;
    }

    private static void validateMoneyRequest(Currency currency, long amount) {
        if (amount <= 0 || (currency != Currency.CURRENCY_VIN && currency != Currency.CURRENCY_XU)) {
            throw new IllegalArgumentException("invalid game amount or currency");
        }
    }

    private void route(String inbox, int op, JournalStore.Access access, java.util.function.Consumer<RoomHost> action) {
        RoomHead head = access.owner().orElse(null);
        if (head == null) {
            error(inbox, ErrorCode.ERROR_CODE_NOT_FOUND);
            return;
        }
        if (!access.permitted()) {
            error(inbox, ErrorCode.ERROR_CODE_PERMISSION_DENIED);
            return;
        }
        if (!access.accepting() && op == SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE) {
            error(inbox, ErrorCode.ERROR_CODE_UNAVAILABLE);
            return;
        }
        RuntimeNode owner = head.ownerNode() == null ? null : nodes.get(head.ownerNode());
        if (owner == null) {
            error(inbox, ErrorCode.ERROR_CODE_ROOM_MOVED);
            return;
        }
        if (!admission.tryAcquire()) {
            error(inbox, ErrorCode.ERROR_CODE_RATE_LIMITED);
            return;
        }
        try {
            owner.route(roomId).orTimeout(2, TimeUnit.SECONDS).whenComplete((handle, failure) -> {
                if (failure != null || handle.isEmpty()) {
                    admission.release();
                    error(inbox, failure == null ? ErrorCode.ERROR_CODE_ROOM_MOVED : ErrorCode.ERROR_CODE_UNAVAILABLE);
                    return;
                }
                try {
                    handle.get().submit(host -> {
                        try {
                            dispatch(host, head, inbox, action);
                        } finally {
                            admission.release();
                        }
                    });
                } catch (java.util.concurrent.RejectedExecutionException e) {
                    admission.release();
                    error(inbox, ErrorCode.ERROR_CODE_UNAVAILABLE);
                }
            });
        } catch (RuntimeException e) {
            admission.release();
            throw e;
        }
    }

    private void dispatch(RoomHost host, RoomHead head, String inbox, java.util.function.Consumer<RoomHost> action) {
        if (host.phase() == RoomHost.Phase.SERVING && host.epoch() == head.ownerEpoch()) {
            action.accept(host);
        } else if (host.phase() == RoomHost.Phase.FAULTED || host.phase() == RoomHost.Phase.RECONCILING) {
            error(inbox, ErrorCode.ERROR_CODE_UNAVAILABLE);
        } else {
            error(inbox, ErrorCode.ERROR_CODE_ROOM_MOVED);
        }
    }

    /** Chỉ đọc: view hoặc outcome của luật lỗi thì trả "chưa phục vụ được", không cô lập phòng đang chạy đúng. */
    private void snapshot(String inbox, RoomHost host, long user) {
        RoomSnapshotResponse snapshot;
        try {
            snapshot = roomSnapshot(host);
            if (host.hasPrivateView()) {
                snapshot = snapshot.toBuilder().setState(ByteString.copyFrom(host.playerState(user))).build();
            }
        } catch (RuntimeException e) {
            host.snapshotPresentationFailed(e);
            error(inbox, ErrorCode.ERROR_CODE_UNAVAILABLE);
            return;
        }
        respond(inbox, Envelope.newBuilder().setBody(snapshot.toByteString()).build());
    }

    static void publishState(Connection nats, RoomHost host) {
        int op = host.hasCustomState() ? StateOp.STATE_OP_CHANGED_VALUE : RoundOp.ROUND_OP_STATE_VALUE;
        var event = Envelope.newBuilder().setOp(op).setRoom(host.roomId())
                .setBody(roomSnapshot(host).toByteString()).build();
        nats.publish(Subjects.roomOut(host.roomId()), event.toByteArray());
    }

    static RoomSnapshotResponse roomSnapshot(RoomHost host) {
        var snapshot = RoomSnapshotResponse.newBuilder().setRoomId(host.roomId()).setVersion(host.stateVersion());
        if (host.hasCustomState()) {
            return snapshot.setState(ByteString.copyFrom(host.publicState())).build();
        }
        var ledger = host.ledger();
        var state = RoundView.newBuilder().setRound(ledger.round()).setBetsOpen(host.betsOpen())
                .setBetClosesAtMs(ledger.closesAt()).setResultRound(ledger.resultRound())
                .setResultCancelled(ledger.resultCancelled())
                .addAllOutcome(host.roundOutcome());
        return snapshot.setState(state.build().toByteString()).build();
    }

    private void respondToCommand(String inbox, RoomHost.CommandReply reply) {
        switch (reply.status()) {
            case COMMITTED -> {
                var receipt = StateReceipt.newBuilder().setVersion(reply.version())
                        .setPayload(ByteString.copyFrom(reply.payload())).build();
                respond(inbox, Envelope.newBuilder().setBody(receipt.toByteString()).build());
            }
            case MOVED -> error(inbox, ErrorCode.ERROR_CODE_ROOM_MOVED);
            case BUSY -> error(inbox, ErrorCode.ERROR_CODE_UNAVAILABLE);
            case MISMATCH -> error(inbox, ErrorCode.ERROR_CODE_DUPLICATE_ACTION_MISMATCH);
            case STALE -> error(inbox, ErrorCode.ERROR_CODE_STALE_STATE);
            case INVALID -> error(inbox, ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
        }
    }

    private void respondToSpin(String inbox, RoomHost.SpinReply reply) {
        if (reply.status() == RoomHost.SpinStatus.COMMITTED) {
            var intent = reply.intent();
            var result = InstantReceipt.newBuilder().setTransferId(intent.transferId().toString())
                    .addAllValues(intent.draw().values()).setPayout(Math.addExact(intent.draw().payout(), reply.jackpot()))
                    .setJackpot(reply.jackpot()).build();
            respond(inbox, Envelope.newBuilder().setBody(result.toByteString()).build());
            return;
        }
        error(inbox, switch (reply.status()) {
            case REJECTED -> ErrorCode.ERROR_CODE_INSUFFICIENT_FUNDS;
            case MOVED -> ErrorCode.ERROR_CODE_ROOM_MOVED;
            case MISMATCH -> ErrorCode.ERROR_CODE_DUPLICATE_ACTION_MISMATCH;
            case INVALID -> ErrorCode.ERROR_CODE_INVALID_ARGUMENT;
            case UNAVAILABLE -> ErrorCode.ERROR_CODE_UNAVAILABLE;
            case RATE_LIMITED -> ErrorCode.ERROR_CODE_RATE_LIMITED;
            case EXPIRED -> ErrorCode.ERROR_CODE_ACTION_EXPIRED;
            case COMMITTED -> throw new IllegalStateException("committed spin needs a receipt");
        });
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
        respond(inbox, Envelope.newBuilder().setError(Error.newBuilder().setCode(code)
                .setRetryAfterMs(code == ErrorCode.ERROR_CODE_RATE_LIMITED ? 250 : 0)).build());
    }

    /** Trả lời mất thì client gửi lại cùng mã; lỗi gửi không được làm hỏng việc của phòng đang chạy trên hộp thư. */
    private void respond(String inbox, Envelope reply) {
        try {
            nats.publish(inbox, reply.toByteArray());
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Không gửi được trả lời phòng " + roomId, e);
        }
    }

    @Override
    public void close() {
        if (dispatcher != null) nats.closeDispatcher(dispatcher);
    }
}
