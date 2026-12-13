package bzn.gateway.bus;

import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import io.nats.client.MessageHandler;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.impl.Headers;
import io.nats.client.impl.NatsMessage;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Cửa duy nhất của gateway ra NATS: một kết nối jnats, vài dispatcher (mỗi dispatcher một luồng) để chia việc nhận
 * sự kiện. Lệnh gửi theo request–reply có timeout.
 */
public final class NatsBus implements AutoCloseable {

    private final Connection connection;
    private final Dispatcher[] dispatchers;

    public NatsBus(String url, String name, int dispatcherCount, MessageHandler eventHandler) throws IOException,
            InterruptedException {
        Options options = new Options.Builder()
                .server(url)
                .connectionName(name)
                .maxReconnects(-1)
                .connectionTimeout(Duration.ofSeconds(5))
                // Nhiều kết nối đăng nhập cùng lúc xếp hàng SUB/PUB vào một hàng đợi ghi; để dư chỗ.
                .maxMessagesInOutgoingQueue(200_000)
                // jnats chỉ dọn request quá hạn theo chu kỳ này (mặc định 5 giây); orTimeout bên dưới lo độ chính xác.
                .requestCleanupInterval(Duration.ofSeconds(1))
                .build();
        this.connection = Nats.connect(options);
        this.dispatchers = new Dispatcher[dispatcherCount];
        for (int i = 0; i < dispatcherCount; i++) {
            dispatchers[i] = connection.createDispatcher(eventHandler);
        }
    }

    /** Gửi lệnh và chờ một reply; future hoàn tất lỗi khi hết giờ hoặc không có ai nhận. */
    public CompletableFuture<Message> request(String subject, Headers headers, byte[] payload, Duration timeout) {
        Message m = NatsMessage.builder().subject(subject).headers(headers).data(payload).build();
        // Hết giờ chính xác bằng orTimeout (TimeoutException); nếu không, future chỉ bị huỷ ở lượt dọn kế tiếp.
        return connection.requestWithTimeout(m, timeout).orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    public void presence(byte[] payload) {
        connection.publish(Subjects.PRESENCE, payload);
    }

    public void subscribe(int shard, String subject) {
        dispatchers[Math.floorMod(shard, dispatchers.length)].subscribe(subject);
    }

    public void unsubscribe(int shard, String subject) {
        dispatchers[Math.floorMod(shard, dispatchers.length)].unsubscribe(subject);
    }

    public RegionalProbe probeRegion(String region) {
        return new RegionalProbe(connection, region);
    }

    public boolean isConnected() {
        return connection.getStatus() == Connection.Status.CONNECTED;
    }

    @Override
    public void close() {
        try {
            connection.close();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
