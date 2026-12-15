package bzn.cell;

import bzn.gateway.bus.Subjects;
import bzn.protocol.client.v1alpha1.BalanceEvent;
import bzn.protocol.client.v1alpha1.BalancesGetResponse;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.LedgerLine;
import bzn.protocol.client.v1alpha1.WalletHistory;
import bzn.protocol.client.v1alpha1.WalletHistoryRequest;
import bzn.protocol.client.v1alpha1.WalletOp;
import bzn.protocol.common.v1alpha1.Balance;
import bzn.protocol.common.v1alpha1.Error;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.wallet.api.WalletService;
import bzn.wallet.pg.OutboxPublisher;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.JetStream;
import io.nats.client.Message;
import io.nats.client.PublishOptions;
import java.util.concurrent.RejectedExecutionException;

/** Ảnh chụp số dư đọc từ ví. Sự kiện phát từ outbox, đợi JetStream xác nhận trước khi xoá dòng chờ phát. */
public final class WalletBalanceRoutes implements AutoCloseable {

    private final Connection nats;
    private final WalletService wallet;
    private final Dispatcher dispatcher;

    public WalletBalanceRoutes(Connection nats, WalletService wallet) {
        this.nats = nats;
        this.wallet = wallet;
        dispatcher = nats.createDispatcher(this::onRequest);
        dispatcher.subscribe(Subjects.WALLET_BALANCES, "wallet-balance-readers");
    }

    public static OutboxPublisher publisher(JetStream jetStream, String stream) {
        return events -> {
            for (var event : events) {
                var update = event.balanceUpdate();
                String eventId = event.eventId().toString();
                var body = BalanceEvent.newBuilder()
                        .setEventId(eventId)
                        .setBalance(toWire(update.balance()))
                        .build();
                var frame = Envelope.newBuilder().setOp(WalletOp.WALLET_OP_BALANCE_EVENT_VALUE)
                        .setBody(body.toByteString()).build();
                var options = PublishOptions.builder().expectedStream(stream).messageId(eventId).build();
                jetStream.publish(Subjects.userOut(update.userId()), frame.toByteArray(), options);
            }
        };
    }

    private void onRequest(Message request) {
        String inbox = request.getReplyTo();
        if (inbox == null) {
            return;
        }
        try {
            Envelope envelope = Envelope.parseFrom(request.getData());
            if (envelope.getOp() == WalletOp.WALLET_OP_HISTORY_VALUE && envelope.getFlags() == 0 && envelope.getRoom() == 0) {
                var filter = WalletHistoryRequest.parseFrom(envelope.getBody());
                int currency = filter.getCurrencyValue();
                if (currency != 1 && currency != 2) throw new IllegalArgumentException();
                wallet.history(RequestUser.parse(request), currency, key(filter.getBeforeTxId()), key(filter.getReferenceId()))
                        .whenComplete((rows, failure) -> {
                            if (failure != null) {
                                readFailure(inbox, failure);
                                return;
                            }
                            var history = WalletHistory.newBuilder();
                            for (var row : rows) {
                                if (history.getEntriesCount() == 30) {
                                    history.setNextBeforeTxId(history.getEntries(29).getTransactionId());
                                    break;
                                }
                                history.addEntries(LedgerLine.newBuilder().setTransactionId(row.transaction().toString())
                                        .setAmount(row.amount()).setBookedAtMs(row.bookedAtMs()));
                            }
                            nats.publish(inbox, Envelope.newBuilder().setBody(history.build().toByteString()).build().toByteArray());
                        });
                return;
            }
            if (envelope.getOp() != WalletOp.WALLET_OP_BALANCES_GET_VALUE || envelope.getFlags() != 0) {
                error(inbox, ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
                return;
            }
            long user = RequestUser.parse(request);
            wallet.balances(user).whenComplete((balances, failure) -> {
                if (failure != null) {
                    readFailure(inbox, failure);
                    return;
                }
                var body = BalancesGetResponse.newBuilder();
                balances.forEach(balance -> body.addBalances(toWire(balance)));
                nats.publish(inbox, Envelope.newBuilder().setBody(body.build().toByteString()).build().toByteArray());
            });
        } catch (InvalidProtocolBufferException | IllegalArgumentException e) {
            error(inbox, ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
        }
    }

    private static java.util.UUID key(String text) {
        if (text.isEmpty()) return null;
        var id = java.util.UUID.fromString(text);
        if (!id.toString().equalsIgnoreCase(text)) throw new IllegalArgumentException();
        return id;
    }

    private static Balance toWire(bzn.wallet.api.Balance balance) {
        return Balance.newBuilder()
                .setCurrencyValue(balance.currency())
                .setAmount(balance.available())
                .setHeld(balance.held())
                .setEpoch(balance.epoch())
                .setVersion(balance.version())
                .build();
    }

    private void readFailure(String inbox, Throwable failure) {
        error(inbox, failure instanceof RejectedExecutionException
                ? ErrorCode.ERROR_CODE_RATE_LIMITED : ErrorCode.ERROR_CODE_UNAVAILABLE);
    }

    private void error(String inbox, ErrorCode code) {
        nats.publish(inbox, Envelope.newBuilder().setError(Error.newBuilder().setCode(code)
                .setRetryAfterMs(code == ErrorCode.ERROR_CODE_RATE_LIMITED ? 250 : 0)).build().toByteArray());
    }

    @Override
    public void close() {
        nats.closeDispatcher(dispatcher);
    }
}
