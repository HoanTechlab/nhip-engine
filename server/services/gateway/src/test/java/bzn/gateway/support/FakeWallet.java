package bzn.gateway.support;

import bzn.protocol.client.v1alpha1.BalanceEvent;
import bzn.protocol.client.v1alpha1.BalancesGetResponse;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.WalletOp;
import bzn.protocol.common.v1alpha1.Balance;
import bzn.protocol.common.v1alpha1.Currency;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Ví giả: trả lời {@code wallet.balances} theo header user và phát {@code user.<id>.out} với BalanceEvent. */
public final class FakeWallet implements AutoCloseable {

    private final Connection nats;
    private Dispatcher dispatcher;
    private final ConcurrentHashMap<Long, Balance> balances = new ConcurrentHashMap<>();

    public FakeWallet(Connection nats) {
        this.nats = nats;
        start();
    }

    /** Bắt đầu trả lời (dùng lại sau {@link #pause()}). */
    public synchronized void start() {
        dispatcher = nats.createDispatcher(this::onGet);
        dispatcher.subscribe("wallet.balances");
    }

    /** Ngừng trả lời để thử trường hợp không có ai nhận. */
    public synchronized void pause() {
        nats.closeDispatcher(dispatcher);
    }

    private void onGet(Message m) {
        long user = Long.parseUnsignedLong(m.getHeaders().getFirst("bzn-user"));
        BalancesGetResponse.Builder body = BalancesGetResponse.newBuilder();
        Balance b = balances.get(user);
        if (b != null) {
            body.addBalances(b);
        }
        nats.publish(m.getReplyTo(), Envelope.newBuilder().setOp(WalletOp.WALLET_OP_BALANCES_GET_VALUE)
                .setBody(body.build().toByteString()).build().toByteArray());
    }

    /** Đổi số dư và phát sự kiện tới user (nếu không ai nghe thì sự kiện mất, như core NATS). */
    public Balance set(long user, long amount) {
        Balance b = setSilently(user, amount);
        nats.publish("user." + user + ".out", Envelope.newBuilder().setOp(WalletOp.WALLET_OP_BALANCE_EVENT_VALUE)
                .setBody(BalanceEvent.newBuilder().setEventId(UUID.randomUUID().toString()).setBalance(b).build()
                        .toByteString()).build().toByteArray());
        return b;
    }

    /** Đổi số dư mà không phát sự kiện (mô phỏng sự kiện bị lỡ hẳn). */
    public Balance setSilently(long user, long amount) {
        return balances.compute(user, (u, old) -> Balance.newBuilder().setCurrency(Currency.CURRENCY_VIN)
                .setAmount(amount).setEpoch(1).setVersion(old == null ? 1 : old.getVersion() + 1).build());
    }

    @Override
    public void close() {
        nats.closeDispatcher(dispatcher);
    }
}
