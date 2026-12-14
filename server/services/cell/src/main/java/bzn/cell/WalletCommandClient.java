package bzn.cell;

import bzn.core.time.Clock;
import bzn.protocol.internal.wallet.v1alpha1.EscrowCommand;
import bzn.protocol.internal.wallet.v1alpha1.EscrowReply;
import bzn.protocol.internal.wallet.v1alpha1.WalletCommandResponse;
import bzn.protocol.internal.wallet.v1alpha1.WalletOwnerRequest;
import bzn.protocol.internal.wallet.v1alpha1.WalletOwnerResponse;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.WalletCommands;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Connection;
import io.nats.client.Message;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

/** Lấy địa chỉ chủ theo phân vùng ở mỗi lần gọi. Bên gọi chịu trách nhiệm gửi lại cùng lệnh khi chưa rõ kết quả. */
public final class WalletCommandClient implements WalletCommands {

    private static final WalletResult UNKNOWN = WalletResult.of(WalletStatus.OUTCOME_UNKNOWN);
    private static final long ROUTE_TTL_NS = TimeUnit.SECONDS.toNanos(30);
    private static final Clock CLOCK = Clock.system();
    private final Connection nats;
    private final String region;
    private final IntFunction<String> fixedOwner;
    private final Duration timeout;
    private final ConcurrentHashMap<Integer, Route> routes = new ConcurrentHashMap<>();

    private record Route(CompletableFuture<String> owner, long expiresAt) { }

    public WalletCommandClient(Connection nats, String region, Duration timeout) {
        this(nats, region, null, timeout);
    }

    /** Có thể cấp tuyến tĩnh ở môi trường thử. Mặc định tra chủ phân vùng qua NATS. */
    public WalletCommandClient(Connection nats, String region, IntFunction<String> ownerForPartition, Duration timeout) {
        WalletCommandRoutes.validateRegion(region);
        if (timeout.toMillis() < 1) {
            throw new IllegalArgumentException("Thời gian chờ lệnh ví phải dương");
        }
        this.nats = nats;
        this.region = region;
        this.fixedOwner = ownerForPartition;
        this.timeout = timeout;
    }

    @Override
    public CompletableFuture<WalletResult> submit(WalletRequest request) {
        if (request.userId() <= 0 || request.txId() == null
                || request instanceof WalletRequest.Credit credit && credit.fromAccount() == null) {
            return CompletableFuture.completedFuture(WalletResult.of(WalletStatus.INVALID));
        }
        int partition = AccountIds.partition(request.userId());
        byte[] payload = WalletCommandWire.encode(request).toByteArray();
        long deadline = CLOCK.nanos() + timeout.toNanos();
        if (fixedOwner != null) {
            return send(fixedOwner.apply(partition), payload, deadline);
        }
        Route route = routes.compute(partition, (part, cached) -> {
            long now = CLOCK.nanos();
            return cached != null && now < cached.expiresAt()
                    ? cached : new Route(lookUp(part), now + ROUTE_TTL_NS);
        });
        return route.owner().thenCompose(owner -> send(owner, payload, deadline))
                .orTimeout(timeout.toNanos(), TimeUnit.NANOSECONDS)
                .handle((reply, failure) -> {
                    WalletResult result = failure == null ? reply : UNKNOWN;
                    if (result.status() == WalletStatus.OUTCOME_UNKNOWN || result.status() == WalletStatus.NOT_OWNER) {
                        routes.remove(partition, route);
                    }
                    return result;
                });
    }

    CompletableFuture<EscrowReply> escrow(EscrowCommand command) {
        int partition = AccountIds.partition(command.getTableId());
        var owner = fixedOwner == null ? lookUp(partition) : CompletableFuture.completedFuture(fixedOwner.apply(partition));
        return owner.thenCompose(node -> {
            if (node == null) throw new IllegalStateException("Chưa có chủ ký quỹ");
            return request(EscrowRoutes.subject(region, node), command.toByteArray(), timeout);
        }).thenApply(reply -> {
            if (reply == null || reply.isStatusMessage()) throw new IllegalStateException("Chưa có trả lời ký quỹ");
            try {
                return EscrowReply.parseFrom(reply.getData());
            } catch (InvalidProtocolBufferException failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    private CompletableFuture<String> lookUp(int partition) {
        var request = WalletOwnerRequest.newBuilder().setPartition(partition).build();
        return request(WalletOwnerRoutes.subject(region), request.toByteArray(), timeout)
                .thenApply(message -> {
                    if (message == null || message.isStatusMessage()) {
                        throw new IllegalStateException("Chưa đọc được chủ phân vùng ví");
                    }
                    try {
                        var response = WalletOwnerResponse.parseFrom(message.getData());
                        if (response.getDirectoryRead() && response.getNodeId().isEmpty()) {
                            return null;
                        }
                        if (response.getDirectoryRead() && response.getOwnerEpoch() > 0) {
                            return response.getNodeId();
                        }
                    } catch (InvalidProtocolBufferException e) {
                        throw new IllegalStateException("Phản hồi tra tuyến ví sai định dạng", e);
                    }
                    throw new IllegalStateException("Chưa đọc được chủ phân vùng ví");
                });
    }

    private CompletableFuture<WalletResult> send(String owner, byte[] payload, long deadline) {
        if (owner == null) {
            return CompletableFuture.completedFuture(WalletResult.of(WalletStatus.NOT_OWNER));
        }
        long remaining = deadline - CLOCK.nanos();
        if (remaining < TimeUnit.MILLISECONDS.toNanos(1)) {
            return CompletableFuture.completedFuture(UNKNOWN);
        }
        return request(WalletCommandRoutes.subject(region, owner), payload, Duration.ofNanos(remaining))
                .handle((reply, failure) -> failure == null ? decode(reply) : UNKNOWN);
    }

    private CompletableFuture<Message> request(String subject, byte[] data, Duration budget) {
        try {
            return nats.requestWithTimeout(subject, data, budget).orTimeout(budget.toNanos(), TimeUnit.NANOSECONDS);
        } catch (IllegalStateException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static WalletResult decode(Message reply) {
        if (reply == null || reply.isStatusMessage()) {
            return UNKNOWN;
        }
        try {
            return WalletCommandWire.decode(WalletCommandResponse.parseFrom(reply.getData()));
        } catch (IllegalArgumentException | InvalidProtocolBufferException e) {
            return UNKNOWN;
        }
    }
}
