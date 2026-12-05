package bzn.runtime;

import bzn.cluster.room.BetIntent;
import bzn.cluster.room.ExcludeDecision;
import bzn.cluster.room.HoldOutcome;
import bzn.cluster.room.Journaled;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletService;
import bzn.wallet.api.WalletStatus;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.JetStreamStatusException;
import io.nats.client.Message;
import io.nats.client.Nats;
import io.nats.client.impl.Headers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Cầu NATS chỉ dùng cho T-S1-3: chốt lệnh A sau khi đã tới phía ví, không chặn xử lý lệnh B. */
final class WalletNatsRig implements AutoCloseable {

    private static final String SOURCE = "test-room-node";
    private static final Duration OLD_REPLY_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration NEW_REPLY_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration MISSING_REPLY_TIMEOUT = Duration.ofSeconds(1);

    record Receipt(String source, WalletRequest request, WalletStatus status, TxState state) {
    }

    private record Result(WalletStatus status, TxState state) {
        private static final Result UNKNOWN = new Result(WalletStatus.OUTCOME_UNKNOWN, null);
    }

    private final Connection roomSide;
    private final Connection walletSide;
    private final WalletService wallet;
    private final Dispatcher dispatcher;
    private final String subject;
    private final CompletableFuture<WalletRequest.Hold> oldHoldAtWallet = new CompletableFuture<>();
    private final CompletableFuture<Void> oldHoldPermit = new CompletableFuture<>();
    private final CompletableFuture<Void> noHoldResponder = new CompletableFuture<>();
    private final List<Receipt> receipts = new CopyOnWriteArrayList<>();
    final List<Throwable> errors = new CopyOnWriteArrayList<>();

    WalletNatsRig(Connection roomSide, Connection walletSide, WalletService wallet, long user) throws Exception {
        this.roomSide = roomSide;
        this.walletSide = walletSide;
        this.wallet = wallet;
        this.subject = "test.ts13.wallet." + user;
        dispatcher = walletSide.createDispatcher(this::onRequest);
        dispatcher.subscribe(subject);
        walletSide.flush(Duration.ofSeconds(5));
    }

    WalletPort port(String source, long user, long game, long expiresAt, boolean loseHolds) {
        return new WalletPort() {
            @Override
            public HoldOutcome hold(Journaled<BetIntent> record) {
                BetIntent bet = record.value();
                String body = "hold " + bet.transferId() + " " + bet.userId() + " " + bet.currency() + " " + game
                        + " " + bet.amount() + " " + expiresAt;
                Result r = call(source, body, loseHolds);
                if ((r.status == WalletStatus.OK || r.status == WalletStatus.DUPLICATE) && r.state == TxState.PENDING) {
                    return HoldOutcome.HELD;
                }
                if (r.status == WalletStatus.INSUFFICIENT_FUNDS || r.status == WalletStatus.DUPLICATE
                        && r.state == TxState.CANCELLED) {
                    return HoldOutcome.REJECTED;
                }
                return HoldOutcome.UNKNOWN;
            }

            @Override
            public boolean cancel(Journaled<ExcludeDecision> record) {
                Result r = call(source, "cancel " + record.value().transferId() + " " + user, false);
                return r.status == WalletStatus.OK || r.status == WalletStatus.DUPLICATE;
            }
        };
    }

    WalletRequest.Hold awaitOldHold() throws Exception {
        return oldHoldAtWallet.get(8, TimeUnit.SECONDS);
    }

    void awaitMissingHoldResponder() throws Exception {
        noHoldResponder.get(5, TimeUnit.SECONDS);
    }

    void deliverOldHold() {
        oldHoldPermit.complete(null);
    }

    List<Receipt> receipts() {
        return List.copyOf(receipts);
    }

    @Override
    public void close() {
        // Khi test thất bại, bỏ lệnh còn nằm ở chốt; không đợi worker hay bỏ lại chốt sống vô hạn.
        oldHoldPermit.cancel(false);
        walletSide.closeDispatcher(dispatcher);
    }

    private Result call(String source, String body, boolean loseHold) {
        // Dùng một subject không có thuê bao để NATS báo không có người nhận; không làm giả kết quả sổ cái.
        Duration timeout = loseHold ? MISSING_REPLY_TIMEOUT
                : "A".equals(source) ? OLD_REPLY_TIMEOUT : NEW_REPLY_TIMEOUT;
        Headers headers = new Headers().add(SOURCE, source);
        String destination = loseHold ? subject + ".no-hold-responder" : subject;
        try {
            Message reply = roomSide.requestWithTimeout(destination, headers, bytes(body), timeout)
                    .get(timeout.toMillis() + 1_000, TimeUnit.MILLISECONDS);
            if (loseHold) {
                return failed(true, new AssertionError("đường mất lệnh giữ của B không được có phản hồi nghiệp vụ"));
            }
            String[] parts = text(reply).split(" ");
            return new Result(WalletStatus.valueOf(parts[0]), "-".equals(parts[1]) ? null : TxState.valueOf(parts[1]));
        } catch (ExecutionException e) {
            // reportNoResponders() chuyển 503 thành ngoại lệ có trạng thái, không phải hết hạn chung.
            if (loseHold && e.getCause() instanceof JetStreamStatusException status && status.getStatus().isNoResponders()) {
                noHoldResponder.complete(null);
                return Result.UNKNOWN;
            }
            return failed(loseHold, e);
        } catch (CancellationException | TimeoutException e) {
            return failed(loseHold, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failed(loseHold, e);
        }
    }

    private Result failed(boolean loseHold, Throwable error) {
        errors.add(error);
        if (loseHold) {
            noHoldResponder.completeExceptionally(error);
        }
        return Result.UNKNOWN;
    }

    private void onRequest(Message msg) {
        try {
            String source = msg.getHeaders().getFirst(SOURCE);
            String[] body = text(msg).split(" ");
            UUID transfer = UUID.fromString(body[1]);
            long user = Long.parseLong(body[2]);
            WalletRequest request = switch (body[0]) {
                case "hold" -> new WalletRequest.Hold(transfer, user, Integer.parseInt(body[3]),
                        Long.parseLong(body[4]), Long.parseLong(body[5]), Long.parseLong(body[6]));
                case "cancel" -> new WalletRequest.Cancel(transfer, user);
                default -> throw new IllegalArgumentException("lệnh thử không hợp lệ: " + body[0]);
            };
            if ("A".equals(source) && request instanceof WalletRequest.Hold hold) {
                if (!oldHoldAtWallet.complete(hold)) {
                    throw new IllegalStateException("A không được gửi lệnh giữ thứ hai");
                }
                oldHoldPermit.thenRun(() -> execute(msg, source, request));
            } else {
                execute(msg, source, request);
            }
        } catch (RuntimeException e) {
            errors.add(e);
        }
    }

    private void execute(Message msg, String source, WalletRequest request) {
        wallet.submit(request).whenComplete((result, error) -> {
            if (error != null) {
                errors.add(error);
            } else {
                receipts.add(new Receipt(source, request, result.status(), result.state()));
                walletSide.publish(msg.getReplyTo(), bytes(result.status().name() + " "
                        + (result.state() == null ? "-" : result.state().name())));
            }
        });
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static String text(Message msg) {
        return new String(msg.getData(), StandardCharsets.UTF_8);
    }
}
