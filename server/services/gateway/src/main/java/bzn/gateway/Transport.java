package bzn.gateway;

import io.netty.channel.IoHandlerFactory;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollIoHandler;
import io.netty.channel.epoll.EpollServerSocketChannel;
import io.netty.channel.epoll.EpollSocketChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.ServerSocketChannel;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.channel.uring.IoUring;
import io.netty.channel.uring.IoUringIoHandler;
import io.netty.channel.uring.IoUringServerSocketChannel;
import io.netty.channel.uring.IoUringSocketChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Loại transport I/O của Netty, tự chọn lúc khởi động: io_uring nếu chạy được, rồi epoll, cuối cùng NIO. */
public final class Transport {

    private static final Logger log = LoggerFactory.getLogger(Transport.class);

    private final GatewayConfig.TransportKind kind;
    private final IoHandlerFactory factory;
    private final Class<? extends ServerSocketChannel> serverChannel;
    private final Class<? extends SocketChannel> clientChannel;

    private Transport(GatewayConfig.TransportKind kind, IoHandlerFactory factory,
                      Class<? extends ServerSocketChannel> serverChannel,
                      Class<? extends SocketChannel> clientChannel) {
        this.kind = kind;
        this.factory = factory;
        this.serverChannel = serverChannel;
        this.clientChannel = clientChannel;
    }

    /** Chọn transport. {@code preferred} = AUTO thì thử lần lượt io_uring, epoll, NIO; chỉ định cụ thể mà không có thì lỗi. */
    public static Transport select(GatewayConfig.TransportKind preferred) {
        boolean auto = preferred == GatewayConfig.TransportKind.AUTO;
        if (auto || preferred == GatewayConfig.TransportKind.IO_URING) {
            if (IoUring.isAvailable()) {
                return chosen(new Transport(GatewayConfig.TransportKind.IO_URING, IoUringIoHandler.newFactory(),
                        IoUringServerSocketChannel.class, IoUringSocketChannel.class));
            }
            String why = String.valueOf(IoUring.unavailabilityCause());
            if (!auto) {
                throw new IllegalStateException("io_uring không dùng được: " + why);
            }
            log.info("io_uring không dùng được ({}), thử epoll", why);
        }
        if (auto || preferred == GatewayConfig.TransportKind.EPOLL) {
            if (Epoll.isAvailable()) {
                return chosen(new Transport(GatewayConfig.TransportKind.EPOLL, EpollIoHandler.newFactory(),
                        EpollServerSocketChannel.class, EpollSocketChannel.class));
            }
            String why = String.valueOf(Epoll.unavailabilityCause());
            if (!auto) {
                throw new IllegalStateException("epoll không dùng được: " + why);
            }
            log.info("epoll không dùng được ({}), dùng NIO", why);
        }
        return chosen(new Transport(GatewayConfig.TransportKind.NIO, NioIoHandler.newFactory(),
                NioServerSocketChannel.class, NioSocketChannel.class));
    }

    private static Transport chosen(Transport t) {
        log.info("transport I/O đã chọn: {}", t.kind);
        return t;
    }

    public GatewayConfig.TransportKind kind() {
        return kind;
    }

    public MultiThreadIoEventLoopGroup newGroup(int threads) {
        return new MultiThreadIoEventLoopGroup(threads, factory);
    }

    public Class<? extends ServerSocketChannel> serverChannel() {
        return serverChannel;
    }

    public Class<? extends SocketChannel> clientChannel() {
        return clientChannel;
    }
}
