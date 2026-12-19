package bzn.gateway;

import bzn.core.time.Clock;
import bzn.gateway.auth.JwtVerifier;
import bzn.gateway.bus.EventRouter;
import bzn.gateway.bus.NatsBus;
import bzn.gateway.bus.RegionalProbe;
import bzn.gateway.bus.Subjects;
import bzn.gateway.metrics.GatewayMetrics;
import bzn.gateway.session.Outbound;
import bzn.gateway.session.Session;
import bzn.gateway.session.SessionRegistry;
import bzn.gateway.wire.Frames;
import bzn.protocol.client.v1alpha1.DirectoryWatch;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.JackpotSnapshot;
import bzn.protocol.client.v1alpha1.RoomChatEvent;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.client.v1alpha1.WalletOp;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.protocol.internal.lobby.v1alpha1.GatewayPresence;
import bzn.protocol.internal.lobby.v1alpha1.OnlineSession;
import com.nimbusds.jose.jwk.JWKSet;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolConfig;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.AttributeKey;
import io.netty.util.concurrent.GlobalEventExecutor;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gateway: nhận WebSocket nhị phân từ client (mỗi khung là một Envelope), xác thực JWT, định tuyến lệnh qua NATS
 * request–reply và đẩy sự kiện từ NATS về client kèm seq để resume. Chỉ bind loopback.
 */
public final class Gateway implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(Gateway.class);

    static final AttributeKey<ClientConnection> CONNECTION = AttributeKey.valueOf("bzn.gateway.connection");
    static final String WS_PATH = "/ws";

    private final GatewayConfig config;
    private final Clock clock;
    private final Transport transport;
    private final GatewayMetrics metrics = new GatewayMetrics();
    private final SessionRegistry registry = new SessionRegistry();
    /** Kết nối đã qua bắt tay WebSocket và được nhận; khác kênh TCP của kiểm tra sức khỏe. */
    private final AtomicInteger sockets = new AtomicInteger();
    private final String instance = java.util.UUID.randomUUID().toString();
    private long generation;
    private final JwtVerifier verifier;
    private final ChannelGroup channels = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE);
    private final NatsBus bus;
    private final RegionalProbe regionalProbe;
    private final EventRouter router;
    private final MultiThreadIoEventLoopGroup boss;
    private final MultiThreadIoEventLoopGroup workers;
    private final Channel serverChannel;
    private volatile boolean stopped;

    private Gateway(GatewayConfig config, Clock clock, String region, boolean management) throws IOException, InterruptedException {
        this.config = config;
        this.clock = clock;
        this.verifier = new JwtVerifier(config.jwks(), config.issuer(), config.audience(), config.jwtSkewMs(), clock);
        this.transport = Transport.select(config.transport());
        // Router nhận sự kiện từ dispatcher NATS; tạo sau bus nên dùng tham chiếu trễ.
        EventRouter[] routerRef = new EventRouter[1];
        String jackpots = Subjects.jackpots(region == null ? "local" : region);
        this.bus = new NatsBus(config.natsUrl(), "bzn-gateway-" + config.gatewayId(), config.natsDispatchers(),
                msg -> {
                    if (jackpots.equals(msg.getSubject())) {
                        publishJackpots(msg.getData());
                    } else if (Subjects.DIRECTORY.equals(msg.getSubject())) {
                        byte[] raw = msg.getData();
                        if (raw.length == 0 || raw.length > 63) return;
                        var module = new String(raw, java.nio.charset.StandardCharsets.US_ASCII);
                        if (!DIRECTORY_ID.matcher(module).matches()) return;
                        var body = DirectoryWatch.newBuilder().setModuleId(module).build();
                        registry.directoryChanged(module, Envelope.newBuilder()
                                .setOp(SystemOp.SYSTEM_OP_DIRECTORY_CHANGED_VALUE)
                                .setBody(body.toByteString()).build().toByteArray());
                    } else if (Subjects.LOBBY_CHAT.equals(msg.getSubject())) {
                        // Tin sảnh có lịch sử riêng, không chiếm bộ đệm phát lại của giao dịch.
                        byte[] frame = msg.getData();
                        if (frame.length <= config.maxFrameBytes() && isLobbyChat(frame)) {
                            for (Session session : registry.all()) session.sendLobbyFrame(frame);
                        }
                    } else {
                        routerRef[0].onMessage(msg);
                    }
                });
        this.regionalProbe = region == null ? null : bus.probeRegion(region);
        this.router = new EventRouter(bus);
        routerRef[0] = router;
        this.boss = transport.newGroup(1);
        this.workers = transport.newGroup(config.ioThreads());
        try {
            bus.subscribe(0, jackpots);
            bus.subscribe(0, Subjects.LOBBY_CHAT);
            bus.subscribe(0, Subjects.DIRECTORY);
            ServerBootstrap b = new ServerBootstrap()
                    .group(boss, workers)
                    .channel(transport.serverChannel())
                    .option(ChannelOption.SO_BACKLOG, 8192)
                    .childOption(ChannelOption.TCP_NODELAY, true)
                    .childOption(ChannelOption.WRITE_BUFFER_WATER_MARK,
                            new WriteBufferWaterMark(config.writeLowWatermark(), config.writeHighWatermark()))
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) {
                            initPipeline(ch, management);
                        }
                    });
            this.serverChannel = b.bind(config.bindHost(), config.port()).sync().channel();
        } catch (RuntimeException | InterruptedException e) {
            abort();
            throw e;
        }
        workers.next().scheduleWithFixedDelay(this::sweepSafely, config.sweepIntervalMs(), config.sweepIntervalMs(),
                TimeUnit.MILLISECONDS);
        log.info("gateway {} lắng nghe {} (transport {})", config.gatewayId(), serverChannel.localAddress(),
                transport.kind());
    }

    // Một dispatcher duy nhất. Mỗi ảnh thay thế ảnh trước, không chiếm bộ đệm phát lại.
    private long lastSampleMs;

    static final java.util.regex.Pattern DIRECTORY_ID = java.util.regex.Pattern.compile("[a-z][a-z0-9-]{0,62}");

    private static boolean isLobbyChat(byte[] frame) {
        try {
            var envelope = Envelope.parseFrom(frame);
            return envelope.getOp() == SystemOp.SYSTEM_OP_CHAT_EVENT_VALUE && envelope.getRoom() == 0
                    && envelope.getSeq() == 0 && envelope.getRid() == 0 && !envelope.hasError()
                    && RoomChatEvent.parseFrom(envelope.getBody()).getRoomId() == 0;
        } catch (com.google.protobuf.InvalidProtocolBufferException invalid) {
            return false;
        }
    }

    private void publishJackpots(byte[] data) {
        if (data.length == 0 || data.length > config.maxFrameBytes()) return;
        try {
            var snapshot = JackpotSnapshot.parseFrom(data);
            if (snapshot.getServerTimeMs() <= lastSampleMs || snapshot.getPotsCount() > 512) return;
            byte[] frame = Frames.response(WalletOp.WALLET_OP_JACKPOT_EVENT_VALUE, 0, 0, snapshot).toByteArray();
            if (frame.length > config.maxFrameBytes()) return;
            lastSampleMs = snapshot.getServerTimeMs();
            for (Session session : registry.all()) {
                session.sendLobbyFrame(frame);
            }
        } catch (com.google.protobuf.InvalidProtocolBufferException ex) {
            log.warn("Bỏ ảnh hũ sai định dạng");
        }
    }

    public static Gateway start(GatewayConfig config, Clock clock) throws IOException, InterruptedException {
        return start(config, clock, null, false);
    }

    static Gateway start(GatewayConfig config, Clock clock, String region, boolean management)
            throws IOException, InterruptedException {
        return new Gateway(config, clock, region, management);
    }

    boolean regionAvailable() {
        return regionalProbe == null || regionalProbe.getAsBoolean();
    }

    boolean ready() {
        return !stopped && bus.isConnected() && regionAvailable();
    }

    private void initPipeline(SocketChannel ch, boolean management) {
        WebSocketServerProtocolConfig ws = WebSocketServerProtocolConfig.newBuilder()
                .websocketPath(WS_PATH)
                .checkStartsWith(false)
                .maxFramePayloadLength(config.maxFrameBytes())
                .allowExtensions(false)
                .handleCloseFrames(true)
                .build();
        ch.pipeline()
                .addLast(new IdleStateHandler(config.idleTimeoutMs(), 0, 0, TimeUnit.MILLISECONDS))
                .addLast(new HttpServerCodec(4096, 8192, 8192))
                .addLast(new HttpObjectAggregator(16 * 1024));
        if (management) {
            ch.pipeline().addLast(new GatewayManagement(this));
        }
        ch.pipeline().addLast(new WebSocketServerProtocolHandler(ws))
                .addLast(new ConnectionHandler(this));
    }

    // ---- truy cập cho ConnectionHandler ----

    GatewayConfig config() {
        return config;
    }

    Clock clock() {
        return clock;
    }

    JwtVerifier verifier() {
        return verifier;
    }

    public void reloadKeys(JWKSet publicKeys) {
        verifier.replaceKeys(publicKeys);
    }

    NatsBus bus() {
        return bus;
    }

    EventRouter router() {
        return router;
    }

    SessionRegistry registry() {
        return registry;
    }

    ChannelGroup channels() {
        return channels;
    }

    public GatewayMetrics metrics() {
        return metrics;
    }

    public int port() {
        return ((InetSocketAddress) serverChannel.localAddress()).getPort();
    }

    public String transportName() {
        return transport.kind().name();
    }

    public int sessionCount() {
        return registry.size();
    }

    public int connectionCount() {
        return channels.size();
    }

    public int roomSubscriptions() {
        return router.roomSubscriptions();
    }

    public int userSubscriptions() {
        return router.userSubscriptions();
    }

    /** Chỉ cho test: tra phiên theo mã. */
    public SessionRegistry registryForTest() {
        return registry;
    }

    public Transport transport() {
        return transport;
    }

    /** Giữ một chỗ kết nối WebSocket; false khi gateway đã đầy. */
    boolean admitConnection() {
        if (sockets.incrementAndGet() <= config.maxConnections()) {
            return true;
        }
        sockets.decrementAndGet();
        metrics.connectionsRejected.increment();
        return false;
    }

    void releaseConnection() {
        sockets.decrementAndGet();
    }

    /**
     * Chừa chỗ cho một phiên mới của tài khoản. Bỏ các phiên đang chờ nối lại, cũ nhất trước. Nếu các phiên còn lại
     * đều đang có kết nối thì từ chối phiên mới, không đá thiết bị đang chơi. Hai lần AUTH đồng thời của cùng tài
     * khoản có thể vượt ngưỡng thêm một phiên.
     */
    boolean reserveSession(long userId) {
        var existing = registry.ofUser(userId);
        int excess = existing.size() - (config.maxSessionsPerUser() - 1);
        for (Session s : existing) {
            if (excess <= 0) {
                break;
            }
            if (s.awaitingResume()) {
                dropSession(s);
                excess--;
            }
        }
        if (excess <= 0) {
            return true;
        }
        metrics.sessionsRejected.increment();
        return false;
    }

    /** Huỷ phiên: bỏ đăng ký sự kiện và đóng kết nối nếu còn. */
    void dropSession(Session s) {
        if (!registry.remove(s)) {
            return;
        }
        Outbound o = s.close();
        router.unsubscribeUser(s);
        for (long room : s.rooms()) {
            router.unsubscribeRoom(room, s);
        }
        if (o != null) {
            o.close();
        }
    }

    /** Gửi ảnh hiện diện theo phần. Chỉ tính phiên còn kết nối, không tính phiên đang chờ nối lại. */
    private void publishPresence(long nowMs) {
        var batch = GatewayPresence.newBuilder().setInstance(instance).setGeneration(++generation);
        for (Session s : registry.all()) {
            if (s.isAttached() && s.tokenExpiryMs() >= nowMs) {
                batch.addSessions(OnlineSession.newBuilder().setUserId(s.userId).addAllRooms(s.rooms()));
                if (batch.getSessionsCount() == 512) {
                    bus.presence(batch.build().toByteArray());
                    batch.clearSessions().setPart(batch.getPart() + 1);
                }
            }
        }
        bus.presence(batch.setLast(true).build().toByteArray());
    }

    private void sweepSafely() {
        try {
            if (!regionAvailable()) {
                // Sổ đệm phiên không thấy sự kiện trong thời gian đứt đường vùng.
                notifyDraining();
                registry.all().forEach(this::dropSession);
                return;
            }
            long nowNanos = clock.nanos();
            long nowMs = clock.millis();
            for (Session s : registry.all()) {
                if (s.detachedLongerThan(nowNanos, config.resumeRetentionMs())) {
                    dropSession(s);
                } else if (nowMs > s.tokenExpiryMs() + config.jwtSkewMs()) {
                    Outbound o = s.outbound();
                    if (o != null) {
                        // JWT hết hạn mà client không làm mới qua AUTH: ngắt, client đăng nhập lại.
                        o.send(Frames.error(0, 0, 0, ErrorCode.ERROR_CODE_UNAUTHENTICATED, "token expired", 0)
                                .toByteArray());
                        o.closeWith(1008, "token expired");
                    }
                }
            }
            publishPresence(nowMs);
        } catch (RuntimeException e) {
            log.warn("sweep lỗi", e);
        }
    }

    /**
     * Rút êm: ngừng nhận kết nối mới, báo SERVER_DRAINING cho mọi kết nối rồi đóng (client tự chuyển sang gateway
     * khác và resume/đồng bộ lại).
     */
    public void drain() throws InterruptedException {
        serverChannel.close().sync();
        notifyDraining();
        long deadline = clock.nanos() + config.drainWaitMs() * 1_000_000L;
        while (!channels.isEmpty() && clock.nanos() < deadline) {
            Thread.sleep(10);
        }
    }

    private void notifyDraining() {
        if (channels.isEmpty()) {
            return;
        }
        byte[] frame = Frames.error(SystemOp.SYSTEM_OP_SERVER_DRAINING_VALUE, 0, 0,
                ErrorCode.ERROR_CODE_SERVER_DRAINING, "gateway draining", 1000).toByteArray();
        for (Channel ch : channels) {
            ClientConnection c = ch.attr(CONNECTION).get();
            if (c != null) {
                c.send(frame);
                c.closeWith(1001, "going away");
            } else {
                ch.close();
            }
        }
    }

    /** Tắt êm: rút êm rồi giải phóng mọi tài nguyên. */
    @Override
    public void close() {
        if (stopped) {
            return;
        }
        try {
            drain();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            abort();
        }
    }

    /** Chết đột ngột (không báo client, đóng cả NATS): dùng cho test mô phỏng gateway sập. */
    public void abort() {
        stopped = true;
        channels.close().awaitUninterruptibly(2, TimeUnit.SECONDS);
        if (regionalProbe != null) {
            regionalProbe.close();
        }
        bus.close();
        boss.shutdownGracefully(0, 1, TimeUnit.SECONDS).awaitUninterruptibly(3, TimeUnit.SECONDS);
        workers.shutdownGracefully(0, 1, TimeUnit.SECONDS).awaitUninterruptibly(3, TimeUnit.SECONDS);
    }
}
