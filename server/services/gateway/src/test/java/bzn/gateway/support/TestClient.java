package bzn.gateway.support;

import bzn.protocol.client.v1alpha1.AuthRequest;
import bzn.protocol.client.v1alpha1.AuthResponse;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.HelloRequest;
import bzn.protocol.client.v1alpha1.ResumeRequest;
import bzn.protocol.client.v1alpha1.SystemOp;
import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/** Client WebSocket nhị phân cho test (java.net.http). Phản hồi ghép theo rid; sự kiện/khung không rid vào hàng đợi. */
public final class TestClient implements AutoCloseable {

    private final WebSocket ws;
    private final LinkedBlockingQueue<Envelope> events = new LinkedBlockingQueue<>();
    private final ConcurrentHashMap<Long, CompletableFuture<Envelope>> pending = new ConcurrentHashMap<>();
    private final AtomicLong rids = new AtomicLong();
    private final CompletableFuture<Integer> closed = new CompletableFuture<>();
    private final ByteArrayOutputStream partial = new ByteArrayOutputStream();

    private TestClient(boolean autoRead, URI uri, String traceparent) {
        HttpClient http = HttpClient.newHttpClient();
        var b = http.newWebSocketBuilder();
        if (traceparent != null) {
            b.header("traceparent", traceparent);
        }
        this.ws = b.buildAsync(uri, new WebSocket.Listener() {
            @Override
            public void onOpen(WebSocket w) {
                if (autoRead) {
                    w.request(1);
                }
            }

            @Override
            public CompletionStage<?> onBinary(WebSocket w, ByteBuffer data, boolean last) {
                byte[] chunk = new byte[data.remaining()];
                data.get(chunk);
                partial.write(chunk, 0, chunk.length);
                if (last) {
                    try {
                        dispatch(Envelope.parseFrom(partial.toByteArray()));
                    } catch (InvalidProtocolBufferException e) {
                        throw new IllegalStateException(e);
                    }
                    partial.reset();
                }
                if (autoRead) {
                    w.request(1);
                }
                return null;
            }

            @Override
            public CompletionStage<?> onClose(WebSocket w, int statusCode, String reason) {
                closed.complete(statusCode);
                return null;
            }

            @Override
            public void onError(WebSocket w, Throwable error) {
                closed.complete(-1);
            }
        }).join();
    }

    public static TestClient connect(int port) {
        return new TestClient(true, URI.create("ws://127.0.0.1:" + port + "/ws"), null);
    }

    public static TestClient connect(int port, String traceparent) {
        return new TestClient(true, URI.create("ws://127.0.0.1:" + port + "/ws"), traceparent);
    }

    /** Client không bao giờ đọc (không cấp "demand"): giả lập client chậm. */
    public static TestClient connectNeverReading(int port) {
        return new TestClient(false, URI.create("ws://127.0.0.1:" + port + "/ws"), null);
    }

    private void dispatch(Envelope e) {
        CompletableFuture<Envelope> f = e.getRid() != 0 && e.getSeq() == 0 ? pending.remove(e.getRid()) : null;
        if (f != null) {
            f.complete(e);
        } else {
            events.add(e);
        }
    }

    public void sendRaw(Envelope e) {
        ws.sendBinary(ByteBuffer.wrap(e.toByteArray()), true).join();
    }

    /** Gửi lệnh với rid mới và chờ phản hồi cùng rid. */
    public Envelope call(int op, long room, ByteString body) {
        return call(op, room, body, 5000);
    }

    public Envelope call(int op, long room, ByteString body, long timeoutMs) {
        long rid = rids.incrementAndGet();
        CompletableFuture<Envelope> f = new CompletableFuture<>();
        pending.put(rid, f);
        sendRaw(Envelope.newBuilder().setOp(op).setRid(rid).setRoom(room).setBody(body).build());
        try {
            return f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IllegalStateException("không có phản hồi cho op " + op, e);
        } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Khung kế tiếp không phải phản hồi (sự kiện, SERVER_DRAINING, lỗi không rid); null nếu hết giờ. */
    public Envelope nextEvent(long timeoutMs) {
        try {
            return events.poll(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public Envelope hello() {
        return call(SystemOp.SYSTEM_OP_HELLO_VALUE, 0,
                HelloRequest.newBuilder().setClientVersion("test").setPlatform("test").setProtocolVersion(1).build()
                        .toByteString());
    }

    /** HELLO + AUTH; trả AuthResponse. */
    public AuthResponse login(String token) {
        hello();
        return auth(token);
    }

    public AuthResponse auth(String token) {
        Envelope r = call(SystemOp.SYSTEM_OP_AUTH_VALUE, 0,
                AuthRequest.newBuilder().setAccessToken(token).build().toByteString());
        if (r.hasError()) {
            throw new IllegalStateException("AUTH lỗi: " + r.getError());
        }
        try {
            return AuthResponse.parseFrom(r.getBody());
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalStateException(e);
        }
    }

    public Envelope resume(String sessionId, String token, long lastSeq) {
        return call(SystemOp.SYSTEM_OP_RESUME_VALUE, 0, ResumeRequest.newBuilder().setSessionId(sessionId)
                .setResumeToken(token).setLastSeq(lastSeq).build().toByteString());
    }

    public Integer awaitClosed(long timeoutMs) {
        try {
            return closed.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return null;
        } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Rớt kết nối đột ngột (không gửi khung đóng). */
    public void drop() {
        ws.abort();
    }

    @Override
    public void close() {
        ws.abort();
    }
}
