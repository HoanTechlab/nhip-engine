package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.WalletHistoryRequest;
import bzn.protocol.client.v1alpha1.WalletOp;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.api.Balance;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletService;
import io.nats.client.Connection;
import io.nats.client.Nats;
import io.nats.client.impl.Headers;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class WalletBalanceRoutesTest {
    @Test
    @SuppressWarnings("try")
    void clientsCanDistinguishAFullQueueFromAnUnavailableWallet() throws Exception {
        try (var broker = BznContainers.nats()) {
            broker.start();
            try (var bus = Nats.connect(BznContainers.natsUrl(broker));
                 var routes = new WalletBalanceRoutes(bus, new BusyWallet())) {
                bus.flush(Duration.ofSeconds(3));
                var balances = Envelope.newBuilder().setOp(WalletOp.WALLET_OP_BALANCES_GET_VALUE).build();
                var history = Envelope.newBuilder().setOp(WalletOp.WALLET_OP_HISTORY_VALUE)
                        .setBody(WalletHistoryRequest.newBuilder().setCurrencyValue(1).build().toByteString()).build();
                for (var frame : List.of(balances, history)) {
                    var error = request(bus, "17", frame).getError();
                    assertThat(error.getCode()).isEqualTo(ErrorCode.ERROR_CODE_RATE_LIMITED);
                    assertThat(error.getRetryAfterMs()).isEqualTo(250);
                }
                var error = request(bus, "18", balances).getError();
                assertThat(error.getCode()).isEqualTo(ErrorCode.ERROR_CODE_UNAVAILABLE);
                assertThat(error.getRetryAfterMs()).isZero();
            }
        }
    }

    private static Envelope request(Connection bus, String user, Envelope frame) throws Exception {
        var headers = new Headers().add(NatsHeaders.USER, user);
        var result = bus.requestWithTimeout(Subjects.WALLET_BALANCES, headers, frame.toByteArray(), Duration.ofSeconds(3))
                .get(4, TimeUnit.SECONDS);
        return Envelope.parseFrom(result.getData());
    }

    private static final class BusyWallet implements WalletService {
        @Override
        public CompletableFuture<List<Balance>> balances(long user) {
            return CompletableFuture.failedFuture(user == 17
                    ? new RejectedExecutionException() : new IllegalStateException());
        }

        @Override
        public CompletableFuture<List<Entry>> history(long user, int currency, UUID before, UUID reference) {
            return CompletableFuture.failedFuture(new RejectedExecutionException());
        }

        @Override
        public CompletableFuture<WalletResult> submit(WalletRequest request) {
            throw new AssertionError();
        }

        @Override
        public void close() {}
    }
}
