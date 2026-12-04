package bzn.gateway.load;

import bzn.gateway.Transport;
import bzn.gateway.GatewayConfig;
import bzn.gateway.metrics.LatencyHistogram;
import bzn.gateway.support.TestKeys;
import bzn.protocol.client.v1alpha1.AuthRequest;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.HelloRequest;
import bzn.protocol.client.v1alpha1.SystemOp;
import com.google.protobuf.ByteString;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketClientProtocolConfig;
import io.netty.handler.codec.http.websocketx.WebSocketClientProtocolHandler;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import java.net.InetSocketAddress;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Bộ máy khách WebSocket nhẹ (Netty) để mở rất nhiều kết nối tới gateway và bắn lệnh. Chỉ dùng cho đo tải. */
final class LoadClients implements AutoCloseable {

    final AtomicInteger ready = new AtomicInteger();
    final AtomicInteger failed = new AtomicInteger();
    final AtomicLong sent = new AtomicLong();
    final AtomicLong replied = new AtomicLong();
    final AtomicLong errors = new AtomicLong();
    final AtomicLong skippedBusy = new AtomicLong();
    /** Độ trễ khứ hồi phía client (gồm cả NATS, phòng giả và nhiễu của client chạy chung máy). */
    final LatencyHistogram rtt = new LatencyHistogram();

    private final MultiThreadIoEventLoopGroup group;
    private final Class<? extends SocketChannel> channelClass;
    private final int port;
    private final TestKeys keys;
    private final int rooms;
    private final int sourceAddresses;
    private final int perSourceAddress;
    private final Semaphore handshakes;
    final Conn[] conns;

    LoadClients(int total, int port, TestKeys keys, int rooms, int eventLoops, int concurrentHandshakes) {
        Transport t = Transport.select(GatewayConfig.TransportKind.AUTO);
        this.group = t.newGroup(eventLoops);
        this.channelClass = t.clientChannel();
        this.port = port;
        this.keys = keys;
        this.rooms = rooms;
        // Mỗi (địa chỉ nguồn, địa chỉ đích, port đích) chỉ có ~28.000 cổng tạm: rải nguồn ra 127.0.0.2, .3, ...
        this.perSourceAddress = 20_000;
        this.sourceAddresses = (total + perSourceAddress - 1) / perSourceAddress;
        this.handshakes = new Semaphore(concurrentHandshakes);
        this.conns = new Conn[total];
    }

    /** Mở kết nối thứ i (chặn khi đang có quá nhiều bắt tay dở). */
    void open(int i) throws InterruptedException {
        handshakes.acquire();
        Conn c = new Conn(i);
        conns[i] = c;
        String src = "127.0.0." + (2 + i / perSourceAddress);
        Bootstrap b = new Bootstrap().group(group).channel(channelClass)
                .option(ChannelOption.TCP_NODELAY, true)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 30_000)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        WebSocketClientProtocolConfig cfg = WebSocketClientProtocolConfig.newBuilder()
                                .webSocketUri("ws://127.0.0.1:" + port + "/ws").maxFramePayloadLength(64 * 1024)
                                .handleCloseFrames(true).build();
                        ch.pipeline().addLast(new HttpClientCodec(), new HttpObjectAggregator(16 * 1024),
                                new WebSocketClientProtocolHandler(cfg), c);
                    }
                });
        b.connect(new InetSocketAddress("127.0.0.1", port), new InetSocketAddress(src, 0)).addListener(f -> {
            if (!f.isSuccess()) {
                c.fail();
            }
        });
    }

    @Override
    public void close() {
        for (Conn c : conns) {
            if (c != null && c.ch != null) {
                c.ch.close();
            }
        }
        group.shutdownGracefully(0, 2, java.util.concurrent.TimeUnit.SECONDS).syncUninterruptibly();
    }

    /** Một kết nối client: HELLO → AUTH → ROOM_JOIN → sẵn sàng nhận lệnh. */
    final class Conn extends SimpleChannelInboundHandler<WebSocketFrame> {
        final int index;
        volatile Channel ch;
        volatile boolean isReady;
        private int stage;
        private boolean released;
        private volatile long sentAtNanos;
        private volatile long outstandingRid;

        Conn(int index) {
            super(false);
            this.index = index;
        }

        private synchronized void releaseOnce() {
            if (!released) {
                released = true;
                handshakes.release();
            }
        }

        void fail() {
            if (!isReady) {
                failed.incrementAndGet();
            }
            releaseOnce();
        }

        long room() {
            return 1 + (index % rooms);
        }

        private void sendEnv(ChannelHandlerContext ctx, Envelope e) {
            ctx.writeAndFlush(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(e.toByteArray())));
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
            if (evt == WebSocketClientProtocolHandler.ClientHandshakeStateEvent.HANDSHAKE_COMPLETE) {
                ch = ctx.channel();
                sendEnv(ctx, Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_HELLO_VALUE).setRid(1)
                        .setBody(HelloRequest.newBuilder().setProtocolVersion(1).build().toByteString()).build());
            }
            super.userEventTriggered(ctx, evt);
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, WebSocketFrame frame) throws Exception {
            try {
                if (!(frame instanceof BinaryWebSocketFrame bin)) {
                    return;
                }
                Envelope e = Envelope.parseFrom(bin.content().nioBuffer());
                if (e.getSeq() != 0 || e.getRid() == 0) {
                    return; // sự kiện
                }
                if (!isReady) {
                    if (e.hasError()) {
                        fail();
                        ctx.close();
                        return;
                    }
                    stage++;
                    if (stage == 1) {
                        sendEnv(ctx, Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_AUTH_VALUE).setRid(2)
                                .setBody(AuthRequest.newBuilder()
                                        .setAccessToken(keys.token(1_000_000L + index, 3_600_000)).build()
                                        .toByteString()).build());
                    } else if (stage == 2) {
                        sendEnv(ctx, Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE).setRid(3)
                                .setRoom(room()).build());
                    } else {
                        isReady = true;
                        ready.incrementAndGet();
                        releaseOnce();
                    }
                    return;
                }
                if (e.getRid() == outstandingRid) {
                    outstandingRid = 0;
                    rtt.record(System.nanoTime() - sentAtNanos);
                    replied.incrementAndGet();
                    if (e.hasError()) {
                        errors.incrementAndGet();
                    }
                }
            } finally {
                frame.release();
            }
        }

        /** Gọi từ luồng bắn lệnh: xếp việc lên event loop của kênh. */
        void sendCommand(long rid) {
            Channel c = ch;
            if (!isReady || c == null) {
                return;
            }
            c.eventLoop().execute(() -> {
                if (outstandingRid != 0) {
                    skippedBusy.incrementAndGet();
                    return;
                }
                outstandingRid = rid;
                sentAtNanos = System.nanoTime();
                c.writeAndFlush(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(Envelope.newBuilder().setOp(2001)
                        .setRid(rid).setRoom(room()).setBody(ByteString.copyFromUtf8("load-load-load-1")).build()
                        .toByteArray())));
                sent.incrementAndGet();
            });
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) throws Exception {
            fail();
            isReady = false;
            super.channelInactive(ctx);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            fail();
            ctx.close();
        }
    }
}
