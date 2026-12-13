package bzn.identity;

import bzn.protocol.internal.wallet.v1alpha1.OpenPlayerRequest;
import bzn.protocol.internal.wallet.v1alpha1.OpenPlayerResponse;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Connection;
import java.time.Duration;
import java.util.function.LongConsumer;

/** Chỉ yêu cầu mở tài khoản rỗng cho định danh đã xác minh. Không nhận số tiền từ HTTP. */
final class PlayerWalletClient implements LongConsumer {
    private final Connection nats;
    private final String subject;

    PlayerWalletClient(Connection nats, String region) {
        if (!region.matches("[a-z0-9][a-z0-9-]{0,31}")) {
            throw new IllegalArgumentException("Mã vùng ví không hợp lệ");
        }
        this.nats = nats;
        this.subject = "wallet." + region + ".players.open.v1";
    }

    @Override
    public void accept(long userId) {
        var request = OpenPlayerRequest.newBuilder().setUserId(userId).build();
        try {
            var response = nats.request(subject, request.toByteArray(), Duration.ofSeconds(3));
            if (response != null && !response.isStatusMessage() && response.getData() != null) {
                var ack = OpenPlayerResponse.parseFrom(response.getData());
                if (ack.getReady() && ack.getUserId() == userId) {
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Ngắt khi mở ví", e);
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalStateException("Phản hồi mở ví không hợp lệ", e);
        }
        throw new IllegalStateException("Chưa xác nhận đủ hai tài khoản ví");
    }
}
