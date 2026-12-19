package bzn.gateway;

import bzn.core.time.Clock;
import bzn.gateway.auth.AuthException;
import bzn.gateway.auth.JwtVerifier;
import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.gateway.session.AbuseWindow;
import bzn.gateway.session.RateLimiter;
import bzn.gateway.session.Session;
import bzn.gateway.wire.Frames;
import bzn.protocol.client.v1alpha1.AuthRequest;
import bzn.protocol.client.v1alpha1.AuthResponse;
import bzn.protocol.client.v1alpha1.DirectoryWatch;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.HelloRequest;
import bzn.protocol.client.v1alpha1.HelloResponse;
import bzn.protocol.client.v1alpha1.ResumeRequest;
import bzn.protocol.client.v1alpha1.ResumeResponse;
import bzn.protocol.client.v1alpha1.RoomMembership;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.client.v1alpha1.WalletOp;
import bzn.protocol.common.v1alpha1.ErrorCode;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Message;
import io.nats.client.impl.Headers;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.util.concurrent.ScheduledFuture;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Xử lý một kết nối client: HELLO → AUTH (hoặc RESUME), rồi định tuyến lệnh theo {@code op} và {@code room}.
 * Mọi callback của kênh này chạy trên một event loop; chỉ phần trả lời từ NATS chạy ở luồng jnats và đi qua
 * {@link ClientConnection} (an toàn đa luồng).
 */
final class ConnectionHandler extends SimpleChannelInboundHandler<WebSocketFrame> {

    private static final Logger log = LoggerFactory.getLogger(ConnectionHandler.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern TRACEPARENT = Pattern.compile("[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}");
    /** Số lần bị giới hạn tần suất trong một cửa sổ trước khi ngắt hẳn kết nối. */
    private static final int MAX_RATE_VIOLATIONS = 500;
    private static final long RATE_ABUSE_WINDOW_NANOS = 10_000_000_000L;

    private final Gateway gw;
    private final GatewayConfig cfg;
    private final Clock clock;

    private ClientConnection conn;
    private RateLimiter preAuthLimiter;
    private Session session;
    private boolean hello;
    private String traceparent;
    private final AbuseWindow abuse = new AbuseWindow(RATE_ABUSE_WINDOW_NANOS, MAX_RATE_VIOLATIONS);
    private boolean admitted;
    /** Đã ngắt vì gửi tràn: bỏ qua các khung còn trong bộ đệm, không trả lỗi cho từng khung. */
    private boolean abusive;
    private ScheduledFuture<?> authTimer;
    private ScheduledFuture<?> slowTimer;

    ConnectionHandler(Gateway gw) {
        super(false);
        this.gw = gw;
        this.cfg = gw.config();
        this.clock = gw.clock();
    }

    // ---- vòng đời kênh ----

    @Override
    public void channelActive(ChannelHandlerContext ctx) throws Exception {
        conn = new ClientConnection(ctx.channel(), cfg.maxPendingWriteBytes(), gw.metrics(), clock);
        ctx.channel().attr(Gateway.CONNECTION).set(conn);
        preAuthLimiter = new RateLimiter(cfg.rateBurst(), cfg.ratePerSecond(), clock.nanos());
        gw.channels().add(ctx.channel());
        // Chưa AUTH/RESUME xong sau authTimeout thì ngắt (chống giữ kết nối rỗng).
        authTimer = ctx.executor().schedule(() -> {
            if (session == null) {
                log.debug("ngắt kết nối chưa xác thực quá hạn");
                ctx.close();
            }
        }, cfg.authTimeoutMs(), TimeUnit.MILLISECONDS);
        super.channelActive(ctx);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        cancel(authTimer);
        cancel(slowTimer);
        if (admitted) {
            admitted = false;
            gw.releaseConnection();
        }
        if (session != null) {
            session.detach(conn);
        }
        super.channelInactive(ctx);
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
        if (evt instanceof WebSocketServerProtocolHandler.HandshakeComplete hc) {
            if (!gw.regionAvailable()) {
                send(Frames.error(SystemOp.SYSTEM_OP_SERVER_DRAINING_VALUE, 0, 0,
                        ErrorCode.ERROR_CODE_SERVER_DRAINING, "regional link unavailable", 1000));
                conn.closeWith(1013, "regional link unavailable");
                return;
            }
            if (!gw.admitConnection()) {
                send(Frames.error(0, 0, 0, ErrorCode.ERROR_CODE_UNAVAILABLE, "gateway full", 1000));
                conn.closeWith(1013, "gateway full");
                return;
            }
            admitted = true;
            String tp = hc.requestHeaders().get(NatsHeaders.TRACEPARENT);
            if (tp != null && TRACEPARENT.matcher(tp).matches()) {
                traceparent = tp;
            }
        } else if (evt instanceof IdleStateEvent) {
            // Im lặng quá hạn (kể cả không có PING): coi như client chết.
            gw.metrics().idleClosed.increment();
            conn.closeWith(1001, "idle timeout");
        }
        super.userEventTriggered(ctx, evt);
    }

    /** Client đọc chậm: socket đầy (vượt high watermark) quá {@code slowClientGraceMs} thì ngắt. */
    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) throws Exception {
        if (!ctx.channel().isWritable()) {
            if (slowTimer == null) {
                slowTimer = ctx.executor().schedule(() -> {
                    if (!ctx.channel().isWritable()) {
                        gw.metrics().slowClientsClosed.increment();
                        log.info("ngắt client đọc chậm (socket đầy quá {} ms)", cfg.slowClientGraceMs());
                        conn.closeWith(1008, "slow consumer");
                    }
                }, cfg.slowClientGraceMs(), TimeUnit.MILLISECONDS);
            }
        } else {
            cancel(slowTimer);
            slowTimer = null;
        }
        super.channelWritabilityChanged(ctx);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.debug("lỗi kênh, đóng", cause);
        ctx.close();
    }

    private static void cancel(ScheduledFuture<?> f) {
        if (f != null) {
            f.cancel(false);
        }
    }

    // ---- nhận khung ----

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, WebSocketFrame frame) {
        try {
            if (frame instanceof BinaryWebSocketFrame bin) {
                handle(bin.content());
            } else {
                conn.closeWith(1003, "binary frames only");
            }
        } catch (RuntimeException e) {
            log.warn("lỗi xử lý khung", e);
            conn.closeWith(1011, "internal error");
        } finally {
            frame.release();
        }
    }

    private void handle(ByteBuf content) {
        if (abusive) {
            return;
        }
        long t0 = clock.nanos();
        Envelope env;
        try {
            env = Envelope.parseFrom(content.nioBuffer());
        } catch (InvalidProtocolBufferException e) {
            send(Frames.error(0, 0, 0, ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "malformed envelope", 0));
            return;
        }
        int op = env.getOp();

        var limit = session == null ? preAuthLimiter
                : op == SystemOp.SYSTEM_OP_LIVE_INPUT_VALUE ? session.liveLimiter : session.limiter;
        int wait = limit.tryAcquire(t0);
        if (wait > 0) {
            gw.metrics().rateLimited.increment();
            send(Frames.error(op, env.getRid(), env.getRoom(), ErrorCode.ERROR_CODE_RATE_LIMITED,
                    "rate limited", wait));
            if (abuse.exceeded(t0)) {
                abusive = true;
                gw.metrics().rateAbuseClosed.increment();
                conn.closeWith(1008, "rate limit abuse");
            }
            return;
        }
        if (op <= 0 || env.hasError() || env.getSeq() != 0 || env.getFlags() != 0) {
            send(Frames.error(op, env.getRid(), env.getRoom(), ErrorCode.ERROR_CODE_INVALID_ARGUMENT,
                    "invalid request header", 0));
            return;
        }

        // Chưa xác thực thì chỉ nhận HELLO, AUTH, RESUME, PING.
        if (session == null && op != SystemOp.SYSTEM_OP_HELLO_VALUE && op != SystemOp.SYSTEM_OP_AUTH_VALUE
                && op != SystemOp.SYSTEM_OP_RESUME_VALUE && op != SystemOp.SYSTEM_OP_PING_VALUE) {
            send(Frames.error(op, env.getRid(), env.getRoom(), ErrorCode.ERROR_CODE_UNAUTHENTICATED,
                    "authenticate first", 0));
            conn.closeWith(1008, "unauthenticated");
            return;
        }

        if (session != null && bzn.core.id.GuestIds.isGuest(session.userId) && !guestOperation(op)) {
            send(Frames.error(op, env.getRid(), env.getRoom(), ErrorCode.ERROR_CODE_PERMISSION_DENIED,
                    "guest scope", 0));
            return;
        }

        switch (op / 1000) {
            case 0 -> handleSystem(env, t0);
            case 1 -> handleWallet(env, t0);
            default -> handleRoomCommand(env, t0);
        }
    }

    private static boolean guestOperation(int op) {
        return switch (op) {
            case SystemOp.SYSTEM_OP_PING_VALUE, SystemOp.SYSTEM_OP_PONG_VALUE, SystemOp.SYSTEM_OP_AUTH_VALUE,
                 SystemOp.SYSTEM_OP_LOBBY_LIST_VALUE, SystemOp.SYSTEM_OP_LOBBY_CHAT_VALUE,
                 SystemOp.SYSTEM_OP_DIRECTORY_WATCH_VALUE,
                 SystemOp.SYSTEM_OP_ROOM_CONTROL_VALUE, SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE,
                 SystemOp.SYSTEM_OP_ROOM_LEAVE_VALUE, SystemOp.SYSTEM_OP_ROOM_SNAPSHOT_VALUE,
                 SystemOp.SYSTEM_OP_ROOM_CHAT_VALUE, SystemOp.SYSTEM_OP_CHAT_HISTORY_VALUE,
                 SystemOp.SYSTEM_OP_TEAM_CHAT_VALUE, SystemOp.SYSTEM_OP_TEAM_HISTORY_VALUE,
                 SystemOp.SYSTEM_OP_MATCH_REPLAY_VALUE, SystemOp.SYSTEM_OP_REPLAY_LIST_VALUE,
                 SystemOp.SYSTEM_OP_LIVE_INPUT_VALUE, SystemOp.SYSTEM_OP_ROOM_VOICE_VALUE -> true;
            default -> false;
        };
    }

    private void handleSystem(Envelope env, long t0) {
        long rid = env.getRid();
        switch (env.getOp()) {
            case SystemOp.SYSTEM_OP_PING_VALUE ->
                send(Frames.response(SystemOp.SYSTEM_OP_PONG_VALUE, rid, 0, com.google.protobuf.ByteString.EMPTY));
            case SystemOp.SYSTEM_OP_PONG_VALUE -> { /* client trả lời PING của server: không cần làm gì */ }
            case SystemOp.SYSTEM_OP_HELLO_VALUE -> onHello(env);
            case SystemOp.SYSTEM_OP_AUTH_VALUE -> onAuth(env);
            case SystemOp.SYSTEM_OP_RESUME_VALUE -> onResume(env);
            case SystemOp.SYSTEM_OP_ROOM_JOIN_VALUE -> onRoomJoin(env, t0);
            case SystemOp.SYSTEM_OP_MATCHMAKING_VALUE, SystemOp.SYSTEM_OP_ROOM_CONTROL_VALUE -> forward(env, Subjects.LOBBY, false, t0, null);
            case SystemOp.SYSTEM_OP_MATCH_REPLAY_VALUE, SystemOp.SYSTEM_OP_REPLAY_LIST_VALUE -> forward(env, Subjects.LOBBY, true, t0, null);
            case SystemOp.SYSTEM_OP_LIVE_INPUT_VALUE -> {
                if (session.membership(env.getRoom()) == null || env.getBody().size() > 288) {
                    send(Frames.error(env.getOp(), rid, env.getRoom(), ErrorCode.ERROR_CODE_PERMISSION_DENIED,
                            "invalid live channel", 0));
                } else {
                    forwardToRoom(env, false, t0, null);
                }
            }
            case SystemOp.SYSTEM_OP_ROOM_VOICE_VALUE,
                 SystemOp.SYSTEM_OP_TEAM_CHAT_VALUE, SystemOp.SYSTEM_OP_TEAM_HISTORY_VALUE -> {
                if (session.membership(env.getRoom()) == null) {
                    send(Frames.error(env.getOp(), rid, env.getRoom(), ErrorCode.ERROR_CODE_PERMISSION_DENIED,
                            "join room first", 0));
                } else {
                    forward(env, Subjects.LOBBY, env.getOp() == SystemOp.SYSTEM_OP_TEAM_HISTORY_VALUE, t0, null);
                }
            }
            case SystemOp.SYSTEM_OP_DIRECTORY_WATCH_VALUE -> onDirectoryWatch(env);
            case SystemOp.SYSTEM_OP_LOBBY_LIST_VALUE ->
                    forward(env, Subjects.LOBBY, true, t0, ok -> {
                        if (ok != null) session.watchLobby();
                    });
            case SystemOp.SYSTEM_OP_QUICK_SEAT_VALUE -> {
                if (!session.watchesLobby() || env.getRoom() != 0) {
                    send(Frames.error(env.getOp(), rid, 0, ErrorCode.ERROR_CODE_PERMISSION_DENIED, "open lobby first", 0));
                } else {
                    forward(env, Subjects.LOBBY, false, t0, null);
                }
            }
            case SystemOp.SYSTEM_OP_LOBBY_CHAT_VALUE, SystemOp.SYSTEM_OP_CHAT_HISTORY_VALUE,
                 SystemOp.SYSTEM_OP_CHAT_MODERATE_VALUE, SystemOp.SYSTEM_OP_ROOM_CHAT_VALUE -> {
                if (env.getRoom() == 0 ? !session.watchesLobby() : !session.rooms().contains(env.getRoom())) {
                    send(Frames.error(env.getOp(), rid, env.getRoom(), ErrorCode.ERROR_CODE_PERMISSION_DENIED,
                            "open channel first", 0));
                } else {
                    forward(env, Subjects.LOBBY, env.getOp() == SystemOp.SYSTEM_OP_CHAT_HISTORY_VALUE, t0, null);
                }
            }
            case SystemOp.SYSTEM_OP_ROOM_SEATS_VALUE, SystemOp.SYSTEM_OP_TABLE_VALUE -> {
                if (!session.rooms().contains(env.getRoom())) {
                    send(Frames.error(env.getOp(), rid, env.getRoom(), ErrorCode.ERROR_CODE_PERMISSION_DENIED,
                            "join room first", 0));
                } else {
                    forward(env, Subjects.LOBBY, env.getOp() == SystemOp.SYSTEM_OP_ROOM_SEATS_VALUE, t0, null);
                }
            }
            case SystemOp.SYSTEM_OP_ROOM_LEAVE_VALUE -> onRoomLeave(env, t0);
            case SystemOp.SYSTEM_OP_ROOM_SNAPSHOT_VALUE -> forwardToRoom(env, true, t0, null);
            default -> send(Frames.error(env.getOp(), rid, env.getRoom(), ErrorCode.ERROR_CODE_INVALID_ARGUMENT,
                    "op not accepted from client", 0));
        }
    }

    private void onDirectoryWatch(Envelope env) {
        if (env.getRoom() == 0 && env.getBody().size() <= 65) {
            try {
                var request = DirectoryWatch.parseFrom(env.getBody());
                String module = request.getModuleId();
                if (request.getUnknownFields().asMap().isEmpty()
                        && (module.isEmpty() || Gateway.DIRECTORY_ID.matcher(module).matches())
                        && session.watchDirectory(conn, gw.registry(), module)) {
                    send(Frames.response(env.getOp(), env.getRid(), 0, request));
                    return;
                }
            } catch (InvalidProtocolBufferException ignored) {
                // Trả cùng một lỗi cho các yêu cầu không hợp lệ.
            }
        }
        send(Frames.error(env.getOp(), env.getRid(), 0, ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "invalid directory", 0));
    }

    private void onHello(Envelope env) {
        HelloRequest req;
        try {
            req = HelloRequest.parseFrom(env.getBody());
        } catch (InvalidProtocolBufferException e) {
            send(Frames.error(env.getOp(), env.getRid(), 0, ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "bad HELLO", 0));
            return;
        }
        int selected = Frames.negotiate(req.getProtocolVersion(), req.getMaxProtocolVersion());
        if (selected == 0 || hello) {
            send(Frames.error(env.getOp(), env.getRid(), 0, ErrorCode.ERROR_CODE_VERSION_UNSUPPORTED,
                    "protocol version unsupported", 0));
            conn.closeWith(1008, "version unsupported");
            return;
        }
        hello = true;
        send(Frames.response(env.getOp(), env.getRid(), 0, HelloResponse.newBuilder()
                .setServerTimeMs(clock.millis())
                .setHeartbeatMs(cfg.heartbeatMs())
                .setProtocolVersion(selected)
                .setMaxFrameBytes(cfg.maxFrameBytes())
                .build()));
    }

    private void onAuth(Envelope env) {
        if (!hello) {
            send(Frames.error(env.getOp(), env.getRid(), 0, ErrorCode.ERROR_CODE_INVALID_ARGUMENT,
                    "HELLO required before AUTH", 0));
            conn.closeWith(1008, "hello required");
            return;
        }
        JwtVerifier.Verified v;
        try {
            v = gw.verifier().verify(AuthRequest.parseFrom(env.getBody()).getAccessToken());
        } catch (AuthException | InvalidProtocolBufferException e) {
            // Lý do chi tiết chỉ ghi log; client nhận thông báo chung.
            log.info("AUTH thất bại: {}", e.getMessage());
            gw.metrics().authFailures.increment();
            send(Frames.error(env.getOp(), env.getRid(), 0, ErrorCode.ERROR_CODE_UNAUTHENTICATED,
                    "invalid token", 0));
            conn.closeWith(1008, "auth failed");
            return;
        }
        if (session != null) {
            // Làm mới JWT trên kết nối đang sống; không được đổi user.
            if (v.userId() != session.userId) {
                gw.metrics().authFailures.increment();
                send(Frames.error(env.getOp(), env.getRid(), 0, ErrorCode.ERROR_CODE_UNAUTHENTICATED,
                        "user mismatch", 0));
                conn.closeWith(1008, "auth failed");
                return;
            }
            session.tokenIssued(v.issuedMs());
            session.refreshTokenExpiry(v.expiryMs());
            send(Frames.response(env.getOp(), env.getRid(), 0, authResponse(session)));
            return;
        }
        if (!gw.reserveSession(v.userId())) {
            send(Frames.error(env.getOp(), env.getRid(), 0, ErrorCode.ERROR_CODE_RATE_LIMITED,
                    "too many sessions", 5000));
            conn.closeWith(1013, "too many sessions");
            return;
        }
        Session s = new Session(UUID.randomUUID().toString(), v.userId(), newResumeToken(), traceparent,
                v.expiryMs(), cfg.resumeBufferEvents(),
                new RateLimiter(cfg.rateBurst(), cfg.ratePerSecond(), clock.nanos()), clock);
        s.tokenIssued(v.issuedMs());
        gw.registry().add(s);
        // Phản hồi AUTH đi trước; đăng ký sự kiện sau cùng nên không sự kiện nào tới trước phản hồi.
        s.attach(conn, Frames.response(env.getOp(), env.getRid(), 0, authResponse(s)).toByteArray());
        session = s;
        cancel(authTimer);
        gw.router().subscribeUser(s);
    }

    private AuthResponse authResponse(Session s) {
        return AuthResponse.newBuilder()
                .setUserId(s.userId)
                .setGuest(bzn.core.id.GuestIds.isGuest(s.userId))
                .setSessionId(s.id)
                .setResumeToken(resumeTokenOf(s))
                .build();
    }

    private static String newResumeToken() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private String resumeTokenOf(Session s) {
        return s.resumeTokenText();
    }

    private void onResume(Envelope env) {
        if (!hello || session != null) {
            send(Frames.error(env.getOp(), env.getRid(), 0, ErrorCode.ERROR_CODE_INVALID_ARGUMENT,
                    "RESUME not allowed here", 0));
            return;
        }
        ResumeRequest req;
        try {
            req = ResumeRequest.parseFrom(env.getBody());
        } catch (InvalidProtocolBufferException e) {
            send(Frames.error(env.getOp(), env.getRid(), 0, ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "bad RESUME", 0));
            return;
        }
        Session s = gw.registry().get(req.getSessionId());
        boolean ok = s != null && s.resume(conn, req.getResumeToken(), req.getLastSeq(),
                next -> Frames.response(env.getOp(), env.getRid(), 0,
                        ResumeResponse.newBuilder().setNextSeq(next).build()).toByteArray());
        if (!ok) {
            // Không đóng kết nối: client được phép AUTH ngay trên kết nối này rồi đồng bộ lại.
            gw.metrics().resumesFailed.increment();
            send(Frames.error(env.getOp(), env.getRid(), 0, ErrorCode.ERROR_CODE_RESUME_FAILED,
                    "resume failed: resync required", 0));
            return;
        }
        gw.metrics().resumesOk.increment();
        session = s;
        cancel(authTimer);
    }

    private void onRoomJoin(Envelope env, long t0) {
        long room = env.getRoom();
        if (room == 0) {
            send(Frames.error(env.getOp(), env.getRid(), 0, ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "room required", 0));
            return;
        }
        var token = new Object();
        if (!session.beginJoin(room, token, cfg.maxRoomsPerSession())) {
            send(Frames.error(env.getOp(), env.getRid(), room, ErrorCode.ERROR_CODE_RATE_LIMITED,
                    "room limit or join pending", 250));
            return;
        }
        // Chỉ đăng ký sau xác nhận. Ảnh chụp sau JOIN lấp khoảng trống trước lúc đăng ký.
        forwardToRoom(env, true, t0, reply -> {
            String membership = null;
            if (reply != null && !reply.getBody().isEmpty()) {
                try {
                    String value = RoomMembership.parseFrom(reply.getBody()).getMembershipId();
                    if (!value.isEmpty()) membership = value;
                } catch (InvalidProtocolBufferException ignored) {
                    // Phòng cũ có thể trả thân phản hồi riêng.
                }
            }
            session.finishJoin(room, token, reply != null, membership, () -> gw.router().subscribeRoom(room, session));
        });
    }

    private void onRoomLeave(Envelope env, long t0) {
        long room = env.getRoom();
        boolean hosted = session.membership(room) != null;
        if (hosted) forward(env, Subjects.LOBBY, false, t0, null);
        session.leave(room, () -> gw.router().unsubscribeRoom(room, session));
        if (!hosted) forwardToRoom(env, false, t0, null);
    }

    private void handleWallet(Envelope env, long t0) {
        if (env.getOp() != WalletOp.WALLET_OP_BALANCES_GET_VALUE
                && env.getOp() != WalletOp.WALLET_OP_HISTORY_VALUE) {
            send(Frames.error(env.getOp(), env.getRid(), env.getRoom(), ErrorCode.ERROR_CODE_INVALID_ARGUMENT,
                    "op not accepted from client", 0));
            return;
        }
        forward(env, Subjects.WALLET_BALANCES, true, t0, null);
    }

    private void handleRoomCommand(Envelope env, long t0) {
        // Lệnh game: không biết nghiệp vụ, chỉ chuyển cho phòng; phòng tự kiểm quyền theo header user.
        forwardToRoom(env, false, t0, null);
    }

    private void forwardToRoom(Envelope env, boolean retrySafe, long t0, Consumer<Envelope> done) {
        if (env.getRoom() == 0) {
            send(Frames.error(env.getOp(), env.getRid(), 0, ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "room required", 0));
            return;
        }
        forward(env, Subjects.roomIn(env.getRoom()), retrySafe, t0, done);
    }

    // ---- chuyển lệnh qua NATS ----

    /**
     * Gửi lệnh bằng NATS request–reply. {@code retrySafe}: lệnh đọc hoặc vào phòng có thể lặp; hết giờ thì trả UNAVAILABLE.
     * Lệnh có thể đổi trạng thái mà hết giờ thì trả OUTCOME_UNKNOWN (lệnh đã rời gateway, kết quả chưa rõ: client
     * tra lại theo actionId, không tạo lệnh mới). Không có ai nhận thì lệnh chắc chắn chưa chạy: UNAVAILABLE.
     */
    private void forward(Envelope env, String subject, boolean retrySafe, long t0, Consumer<Envelope> done) {
        Headers h = new Headers();
        h.add(NatsHeaders.USER, Long.toUnsignedString(session.userId));
        h.add(NatsHeaders.ISSUED_MS, Long.toString(session.issuedMs()));
        h.add(NatsHeaders.SESSION, session.id);
        h.add(NatsHeaders.GATEWAY, cfg.gatewayId());
        long room = env.getRoom();
        if (room != 0 && session.rooms().contains(room)) {
            h.add(NatsHeaders.JOINED_ROOM, Long.toUnsignedString(room));
            String membership = session.membership(room);
            if (membership != null) h.add(NatsHeaders.MEMBERSHIP, membership);
        }
        if (session.traceparent != null) {
            h.add(NatsHeaders.TRACEPARENT, session.traceparent);
        }
        java.util.concurrent.CompletableFuture<Message> f;
        try {
            f = gw.bus().request(subject, h, env.toByteArray(), Duration.ofMillis(cfg.requestTimeoutMs()));
        } catch (RuntimeException e) {
            log.warn("không gửi được lệnh tới NATS: {}", e.toString());
            send(unavailable(env));
            if (done != null) {
                done.accept(null);
            }
            return;
        }
        long inbound = clock.nanos() - t0;
        gw.metrics().commands.increment();
        gw.metrics().inbound.record(inbound);
        ClientConnection c = conn;
        f.whenComplete((msg, err) -> onReply(c, env, retrySafe, inbound, done, msg, err));
    }

    /** Chạy ở luồng jnats. */
    private void onReply(ClientConnection c, Envelope req, boolean retrySafe, long inboundNanos,
                         Consumer<Envelope> done, Message msg, Throwable err) {
        long tReply = clock.nanos();
        if (err != null) {
            Envelope e = failure(req, err, retrySafe);
            c.send(e.toByteArray());
            if (done != null) {
                done.accept(null);
            }
            return;
        }
        Envelope out;
        try {
            Envelope r = Envelope.parseFrom(msg.getData());
            Envelope.Builder b = r.toBuilder().clearSeq().setRid(req.getRid()).setRoom(req.getRoom());
            if (r.getOp() == 0) {
                b.setOp(req.getOp());
            }
            out = b.build();
        } catch (InvalidProtocolBufferException e) {
            out = Frames.error(req.getOp(), req.getRid(), req.getRoom(), ErrorCode.ERROR_CODE_INTERNAL,
                    "bad reply from upstream", 0);
        }
        if (done != null) {
            done.accept(!out.hasError() || out.getError().getCode() == ErrorCode.ERROR_CODE_UNSPECIFIED ? out : null);
        }
        c.send(out.toByteArray(), tDone -> {
            long outbound = tDone - tReply;
            gw.metrics().outbound.record(outbound);
            gw.metrics().total.record(inboundNanos + outbound);
            gw.metrics().replies.increment();
        });
    }

    private Envelope failure(Envelope req, Throwable err, boolean retrySafe) {
        Throwable cause = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
        if (cause instanceof TimeoutException || cause instanceof CancellationException
                && !String.valueOf(cause.getMessage()).toLowerCase(java.util.Locale.ROOT).contains("no responders")) {
            gw.metrics().requestTimeouts.increment();
            if (!retrySafe) {
                return Frames.error(req.getOp(), req.getRid(), req.getRoom(),
                        ErrorCode.ERROR_CODE_OUTCOME_UNKNOWN, "no reply in time; check by actionId", 0);
            }
        }
        return unavailable(req);
    }

    private static Envelope unavailable(Envelope req) {
        return Frames.error(req.getOp(), req.getRid(), req.getRoom(), ErrorCode.ERROR_CODE_UNAVAILABLE,
                "service unavailable", 1000);
    }

    private void send(Envelope e) {
        conn.send(e.toByteArray());
    }
}
