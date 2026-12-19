package bzn.gateway.session;

import bzn.core.time.Clock;
import bzn.gateway.wire.Frames;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongFunction;

/**
 * Phiên của một user trên gateway này. Sống lâu hơn một kết nối: khi kết nối rớt, phiên được giữ
 * {@code resumeRetentionMs} và tiếp tục gom sự kiện vào bộ đệm vòng để client resume.
 *
 * <p>Mọi thay đổi seq/bộ đệm/kết nối nằm trong một khoá của phiên. Khoá được giữ cả lúc giao khung cho kết nối
 * (việc đó chỉ xếp hàng ghi vào event loop, không chặn), nhờ vậy thứ tự ghi ra socket luôn đúng thứ tự seq.
 */
public final class Session {

    public final String id;
    public final long userId;
    public final String traceparent;
    public final RateLimiter limiter;
    public final RateLimiter liveLimiter;
    private final String resumeTokenText;
    private final byte[] resumeToken;
    private final Clock clock;
    private final EventRing ring;
    /** Phòng đã tham gia (đã đăng ký nhận sự kiện) qua ROOM_JOIN. */
    private final Set<Long> rooms = ConcurrentHashMap.newKeySet();

    private final java.util.Map<Long, String> memberships = new java.util.HashMap<>();
    private final java.util.Map<Long, Object> joining = new java.util.HashMap<>();

    /** Đang chờ JOIN không cấp quyền gửi lệnh, nhận chat hoặc tính vào hiện diện. */
    public synchronized boolean beginJoin(long room, Object token, int limit) {
        if (closed || joining.containsKey(room) || !rooms.contains(room) && rooms.size() + joining.size() >= limit) {
            return false;
        }
        joining.put(room, token);
        return true;
    }

    public synchronized void finishJoin(long room, Object token, boolean ok, Runnable subscribe) {
        finishJoin(room, token, ok, null, subscribe);
    }

    public synchronized void finishJoin(long room, Object token, boolean ok, String membership, Runnable subscribe) {
        if (joining.remove(room, token) && !closed && ok) {
            if (membership != null) memberships.put(room, membership);
            if (rooms.add(room)) subscribe.run();
        }
    }

    public synchronized String membership(long room) {
        return memberships.get(room);
    }

    /** Một sự kiện trễ từ lần vào trước không được đẩy người vừa được mời lại ra ngoài. */
    public synchronized void removed(long room, String membership, Runnable unsubscribe, byte[] event) {
        if (!membership.equals(memberships.get(room))) {
            if (!rooms.contains(room)) joining.remove(room);
            return;
        }
        leave(room, unsubscribe);
        emit(event);
    }

    public synchronized void leave(long room, Runnable unsubscribe) {
        joining.remove(room);
        memberships.remove(room);
        if (rooms.remove(room)) {
            unsubscribe.run();
        }
    }

    private long seq;
    private Outbound out;
    private boolean watchingLobby;
    private SessionRegistry directoryIndex;
    private String directory = "";

    /** Chỉ socket hiện hành được thay đăng ký. Không phát lại tín hiệu của kết nối cũ. */
    public synchronized boolean watchDirectory(Outbound source, SessionRegistry index, String module) {
        if (closed || out == null || out != source) return false;
        if (!directory.equals(module)) {
            forgetDirectory();
            if (!module.isEmpty()) {
                directory = module;
                directoryIndex = index;
                index.watch(module, this);
            }
        }
        return true;
    }

    private void forgetDirectory() {
        if (directoryIndex != null) directoryIndex.unwatch(directory, this);
        directoryIndex = null;
        directory = "";
    }

    synchronized void sendDirectory(String module, byte[] frame) {
        if (!closed && out != null && directory.equals(module)) out.send(frame);
    }

    public synchronized void watchLobby() {
        watchingLobby = true;
    }

    public synchronized boolean watchesLobby() {
        return watchingLobby && !closed;
    }

    public synchronized void sendLobbyFrame(byte[] frame) {
        if (watchingLobby && !closed && out != null) out.send(frame);
    }
    private long detachedAtNanos;
    private volatile long tokenExpiryMs;
    private volatile long issuedMs;

    public long issuedMs() { return issuedMs; }
    public void tokenIssued(long issued) { issuedMs = issued; }
    private boolean closed;

    public Session(String id, long userId, String resumeToken, String traceparent, long tokenExpiryMs,
                   int ringCapacity, RateLimiter limiter, Clock clock) {
        this.id = id;
        this.userId = userId;
        this.resumeTokenText = resumeToken;
        this.resumeToken = resumeToken.getBytes(StandardCharsets.UTF_8);
        this.traceparent = traceparent;
        this.tokenExpiryMs = tokenExpiryMs;
        this.ring = new EventRing(ringCapacity);
        this.limiter = limiter;
        this.liveLimiter = new RateLimiter(12, 65, clock.nanos());
        this.clock = clock;
    }

    public String resumeTokenText() {
        return resumeTokenText;
    }

    public Set<Long> rooms() {
        return rooms;
    }

    public long tokenExpiryMs() {
        return tokenExpiryMs;
    }

    public void refreshTokenExpiry(long expiryMs) {
        this.tokenExpiryMs = expiryMs;
    }

    /**
     * Gắn kết nối đầu tiên của phiên mới; khung phản hồi AUTH được gửi trước mọi sự kiện. Sự kiện chỉ bắt đầu tới
     * sau khi gateway đăng ký subscription (xem Gateway), nên không có sự kiện nào bị lỡ ở khe này.
     */
    public synchronized void attach(Outbound o, byte[] firstFrame) {
        o.send(firstFrame);
        this.out = o;
        this.detachedAtNanos = 0;
    }

    public synchronized Outbound outbound() {
        return out;
    }

    /** Nhận một sự kiện (khung chưa có seq): cấp seq, lưu bộ đệm, gửi nếu đang có kết nối. */
    public void emitRoom(long room, byte[] event) {
        emitRoom(room, event, null);
    }

    public synchronized void emitRoom(long room, byte[] event, java.util.Set<String> audience) {
        String membership = memberships.get(room);
        if (rooms.contains(room) && (audience == null || membership != null && audience.contains(membership))) {
            emit(event);
        }
    }

    /** Ảnh đầy đủ kế tiếp tự bù ảnh mất. Không chiếm chỗ trong vòng lưu sự kiện bền. */
    public synchronized void live(long room, byte[] frame, java.util.Map<String, Long> audience) {
        var membership = memberships.get(room);
        if (membership == null || out == null || closed) return;
        Long revoked = audience.get(membership);
        if (revoked != null && issuedMs > revoked) out.live(frame);
    }

    public synchronized void emit(byte[] baseEvent) {
        if (closed) {
            return;
        }
        byte[] frame = Frames.withSeq(baseEvent, ++seq);
        ring.add(frame);
        if (out != null) {
            out.send(frame);
        }
    }

    /**
     * Resume trên kết nối mới. Thành công khi token đúng, JWT của phiên chưa hết hạn và bộ đệm còn đủ sự kiện
     * sau {@code lastSeq}: gửi phản hồi rồi phát lại phần thiếu, sau đó mới nhận kết nối mới (kết nối cũ, nếu còn,
     * bị đóng). Thất bại không đổi gì.
     */
    public synchronized boolean resume(Outbound newOut, String token, long lastSeq, LongFunction<byte[]> response) {
        if (closed || !MessageDigest.isEqual(resumeToken, token.getBytes(StandardCharsets.UTF_8))) {
            return false;
        }
        if (clock.millis() > tokenExpiryMs || lastSeq > seq || (lastSeq < seq && !ring.covers(lastSeq + 1))) {
            return false;
        }
        newOut.send(response.apply(seq + 1));
        if (lastSeq < seq) {
            ring.replayFrom(lastSeq + 1, newOut::send);
        }
        forgetDirectory();
        Outbound old = out;
        out = newOut;
        detachedAtNanos = 0;
        if (old != null && old != newOut) {
            old.close();
        }
        return true;
    }

    /** Kết nối rớt: giữ phiên để resume. Bỏ qua nếu kết nối đã bị thay (resume sang kết nối khác). */
    public synchronized void detach(Outbound o) {
        if (out == o) {
            forgetDirectory();
            out = null;
            detachedAtNanos = clock.nanos();
        }
    }

    public synchronized boolean isAttached() {
        return out != null;
    }

    /** Đã từng gắn kết nối, nay rớt và đang chờ nối lại. Phiên vừa tạo chưa gắn kết nối không tính. */
    public synchronized boolean awaitingResume() {
        return out == null && detachedAtNanos != 0 && !closed;
    }

    public synchronized boolean detachedLongerThan(long nowNanos, long retentionMs) {
        return out == null && detachedAtNanos != 0 && nowNanos - detachedAtNanos > retentionMs * 1_000_000L;
    }

    /** Đóng phiên (hết hạn lưu hoặc bị đá); sự kiện đến sau đó bị bỏ. */
    public synchronized Outbound close() {
        closed = true;
        forgetDirectory();
        joining.clear();
        Outbound o = out;
        out = null;
        return o;
    }

    public synchronized long lastSeq() {
        return seq;
    }
}
