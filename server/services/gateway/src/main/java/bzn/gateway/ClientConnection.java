package bzn.gateway;

import bzn.core.time.Clock;
import bzn.gateway.metrics.GatewayMetrics;
import bzn.gateway.session.Outbound;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Đầu ra của một kết nối WebSocket. Gọi được từ mọi luồng. Tự đếm số byte đã xếp hàng mà chưa ghi xong ra socket;
 * vượt ngưỡng cứng thì ngắt (client đọc quá chậm), nên bộ nhớ gateway không phình theo client chậm.
 */
final class ClientConnection implements Outbound {

    private static final Logger log = LoggerFactory.getLogger(ClientConnection.class);

    private final Channel channel;
    private final int maxPendingBytes;
    private final GatewayMetrics metrics;
    private final Clock clock;
    private final AtomicLong pendingBytes = new AtomicLong();
    private final AtomicBoolean closing = new AtomicBoolean();

    ClientConnection(Channel channel, int maxPendingBytes, GatewayMetrics metrics, Clock clock) {
        this.channel = channel;
        this.maxPendingBytes = maxPendingBytes;
        this.metrics = metrics;
        this.clock = clock;
    }

    Channel channel() {
        return channel;
    }

    @Override
    public void send(byte[] frame) {
        send(frame, null);
    }

    @Override
    public void live(byte[] frame) {
        if (channel.isWritable()) send(frame);
    }

    /** {@code onWritten} nhận nano giây (đồng hồ gateway) lúc ghi xong ra socket; chỉ gọi khi ghi thành công. */
    void send(byte[] frame, LongConsumer onWritten) {
        if (closing.get() || !channel.isActive()) {
            return;
        }
        if (pendingBytes.addAndGet(frame.length) > maxPendingBytes) {
            metrics.slowClientsClosed.increment();
            log.info("ngắt client đọc chậm: {} byte chờ ghi", pendingBytes.get());
            closeWith(1008, "slow consumer");
            return;
        }
        channel.writeAndFlush(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(frame))).addListener(f -> {
            pendingBytes.addAndGet(-frame.length);
            if (f.isSuccess() && onWritten != null) {
                onWritten.accept(clock.nanos());
            }
        });
    }

    /** Gửi khung đóng WebSocket (mã trạng thái RFC 6455) rồi đóng kết nối sau khi khung ra socket. */
    @Override
    public void closeWith(int status, String reason) {
        if (closing.compareAndSet(false, true)) {
            channel.writeAndFlush(new CloseWebSocketFrame(status, reason)).addListener(ChannelFutureListener.CLOSE);
        }
    }

    @Override
    public void close() {
        closing.set(true);
        channel.close();
    }
}
