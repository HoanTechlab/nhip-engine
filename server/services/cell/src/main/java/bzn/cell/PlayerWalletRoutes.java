package bzn.cell;

import bzn.protocol.internal.wallet.v1alpha1.OpenPlayerRequest;
import bzn.protocol.internal.wallet.v1alpha1.OpenPlayerResponse;
import bzn.wallet.pg.PgWalletService;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import java.sql.SQLException;

/** Kênh nội bộ theo vùng. Chỉ chủ đang giữ phân vùng ghi và trả lời, ví khác không mở kết nối SQL. */
public final class PlayerWalletRoutes implements AutoCloseable {
    private final Connection nats;
    private final PgWalletService wallet;
    private final Dispatcher dispatcher;

    public PlayerWalletRoutes(Connection nats, String region, PgWalletService wallet) {
        WalletCommandRoutes.validateRegion(region);
        this.nats = nats;
        this.wallet = wallet;
        dispatcher = nats.createDispatcher(this::receive);
        dispatcher.setPendingLimits(256, 16_384);
        dispatcher.subscribe("wallet." + region + ".players.open.v1");
    }

    private void receive(Message message) {
        if (message.getReplyTo() == null || message.getData() == null || message.getData().length > 16) {
            return;
        }
        try {
            long user = OpenPlayerRequest.parseFrom(message.getData()).getUserId();
            if (wallet.ensurePlayer(user)) {
                var reply = OpenPlayerResponse.newBuilder().setUserId(user).setReady(true).build();
                nats.publish(message.getReplyTo(), reply.toByteArray());
            }
        } catch (InvalidProtocolBufferException | SQLException | IllegalStateException e) {
            System.getLogger(PlayerWalletRoutes.class.getName()).log(System.Logger.Level.WARNING,
                    "Không thể xác nhận mở tài khoản ví", e);
        }
    }

    @Override
    public void close() {
        nats.closeDispatcher(dispatcher);
    }
}
