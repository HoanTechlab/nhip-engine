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
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ví giả nhiều loại tiền (VIN, XU), mỗi (user, loại tiền) có dãy {@code version} riêng như ví thật. Trả lời
 * {@code wallet.balances} bằng số dư MỌI loại tiền của user (header {@code bzn-user}) và phát
 * {@code user.<id>.out}. Tách khỏi {@link FakeWallet} (chỉ VIN) để không đổi các test S2.
 */
public final class MultiCurrencyWallet implements AutoCloseable {

    private final Connection nats;
    private final Dispatcher dispatcher;
    private final ConcurrentHashMap<String, Balance> balances = new ConcurrentHashMap<>();

    public MultiCurrencyWallet(Connection nats) {
        this.nats = nats;
        this.dispatcher = nats.createDispatcher(this::onGet);
        dispatcher.subscribe("wallet.balances");
    }

    private static String key(long user, Currency currency) {
        return user + ":" + currency.getNumber();
    }

    private void onGet(Message m) {
        long user = Long.parseUnsignedLong(m.getHeaders().getFirst("bzn-user"));
        BalancesGetResponse.Builder body = BalancesGetResponse.newBuilder();
        balances.entrySet().stream()
                .filter(e -> e.getKey().startsWith(user + ":"))
                .map(java.util.Map.Entry::getValue)
                .sorted(Comparator.comparingInt(b -> b.getCurrency().getNumber()))
                .forEach(body::addBalances);
        nats.publish(m.getReplyTo(), Envelope.newBuilder().setOp(WalletOp.WALLET_OP_BALANCES_GET_VALUE)
                .setBody(body.build().toByteString()).build().toByteArray());
    }

    /** Đổi số dư, tăng version của CHÍNH loại tiền đó; phát sự kiện nếu {@code publish}. */
    public Balance set(long user, Currency currency, long amount, boolean publish) {
        Balance b = balances.compute(key(user, currency), (k, old) -> Balance.newBuilder()
                .setCurrency(currency).setAmount(amount).setEpoch(1)
                .setVersion(old == null ? 1 : old.getVersion() + 1).build());
        if (publish) {
            publish(user, b);
        }
        return b;
    }

    /** Phát một sự kiện số dư tuỳ ý (kể cả cũ) mà không đổi số dư trong ví: để thử sự kiện đến sai thứ tự. */
    public void publish(long user, Balance b) {
        nats.publish("user." + user + ".out", Envelope.newBuilder().setOp(WalletOp.WALLET_OP_BALANCE_EVENT_VALUE)
                .setBody(BalanceEvent.newBuilder().setEventId(UUID.randomUUID().toString()).setBalance(b).build()
                        .toByteString()).build().toByteArray());
    }

    @Override
    public void close() {
        nats.closeDispatcher(dispatcher);
    }
}
