package bzn.cell;

import bzn.protocol.internal.wallet.v1alpha1.WalletCommandRequest;
import bzn.wallet.api.WalletCommands;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Pattern;

/** Chủ ví nhận lệnh theo địa chỉ của tiến trình. Quyền ghi do sổ ví xác nhận khi commit. */
public final class WalletCommandRoutes implements AutoCloseable {

    private static final Pattern REGION = Pattern.compile("[a-z0-9][a-z0-9-]{0,31}");
    private static final int MAX_BYTES = 4096;
    private static final WalletResult UNKNOWN = WalletResult.of(WalletStatus.OUTCOME_UNKNOWN);
    private final Connection nats;
    private final WalletCommands wallet;
    private final Dispatcher dispatcher;

    public WalletCommandRoutes(Connection nats, String region, String nodeId, WalletCommands wallet) {
        String subject = subject(region, nodeId);
        this.nats = nats;
        this.wallet = wallet;
        this.dispatcher = nats.createDispatcher(this::receive);
        dispatcher.subscribe(subject);
    }

    static void validateRegion(String region) {
        if (!REGION.matcher(region).matches()) {
            throw new IllegalArgumentException("Mã vùng ví phải là một thành phần subject");
        }
    }

    static String subject(String region, String nodeId) {
        validateRegion(region);
        if (nodeId.isBlank()) {
            throw new IllegalArgumentException("Thiếu mã tiến trình ví");
        }
        String key = Base64.getUrlEncoder().withoutPadding().encodeToString(nodeId.getBytes(StandardCharsets.UTF_8));
        return "wallet." + region + ".node." + key + ".command.v1";
    }

    private void receive(Message message) {
        String inbox = message.getReplyTo();
        if (inbox == null) {
            return;
        }
        var data = message.getData();
        if (data == null || data.length > MAX_BYTES) {
            reply(inbox, WalletResult.of(WalletStatus.INVALID));
            return;
        }
        WalletRequest request;
        try {
            request = WalletCommandWire.decode(WalletCommandRequest.parseFrom(data));
        } catch (IllegalArgumentException | InvalidProtocolBufferException e) {
            reply(inbox, WalletResult.of(WalletStatus.INVALID));
            return;
        }
        try {
            wallet.submit(request).whenComplete((result, failure) -> reply(inbox, failure == null && result != null
                    ? result : UNKNOWN));
        } catch (RuntimeException e) {
            reply(inbox, UNKNOWN);
        }
    }

    private void reply(String inbox, WalletResult result) {
        nats.publish(inbox, WalletCommandWire.encode(result).toByteArray());
    }

    @Override
    public void close() {
        nats.closeDispatcher(dispatcher);
    }
}
