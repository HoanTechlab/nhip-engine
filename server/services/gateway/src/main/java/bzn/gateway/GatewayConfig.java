package bzn.gateway;

import com.nimbusds.jose.jwk.JWKSet;
import java.net.InetAddress;
import java.net.UnknownHostException;

/** Cấu hình gateway. Tạo bằng {@link #builder}; mặc định hợp với môi trường dev. */
public record GatewayConfig(
        String gatewayId,
        String bindHost,
        int port,
        String natsUrl,
        JWKSet jwks,
        String issuer,
        String audience,
        long jwtSkewMs,
        TransportKind transport,
        int ioThreads,
        int natsDispatchers,
        int maxFrameBytes,
        int heartbeatMs,
        int idleTimeoutMs,
        int authTimeoutMs,
        int requestTimeoutMs,
        int resumeBufferEvents,
        long resumeRetentionMs,
        int sweepIntervalMs,
        int writeLowWatermark,
        int writeHighWatermark,
        int slowClientGraceMs,
        int maxPendingWriteBytes,
        int rateBurst,
        int ratePerSecond,
        int maxRoomsPerSession,
        int maxConnections,
        int maxSessionsPerUser,
        int drainWaitMs) {

    public enum TransportKind { AUTO, IO_URING, EPOLL, NIO }

    public GatewayConfig {
        // Gateway không bao giờ mở port ra mọi giao diện mạng (AGENTS.md).
        try {
            if (!InetAddress.getByName(bindHost).isLoopbackAddress()) {
                throw new IllegalArgumentException("gateway chỉ được bind loopback, nhận: " + bindHost);
            }
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("bindHost không hợp lệ: " + bindHost, e);
        }
        if (maxConnections < 1 || maxSessionsPerUser < 1) {
            throw new IllegalArgumentException("giới hạn kết nối và phiên phải dương");
        }
    }

    public static Builder builder(String natsUrl, JWKSet jwks) {
        return new Builder(natsUrl, jwks);
    }

    /** Builder có giá trị mặc định; các trường công khai để test chỉnh nhanh. */
    public static final class Builder {
        public String gatewayId = "gw-1";
        public String bindHost = "127.0.0.1";
        public int port = 8080;
        public final String natsUrl;
        public final JWKSet jwks;
        public String issuer = "bzn-auth";
        public String audience = "bzn-gateway";
        public long jwtSkewMs = 5_000;
        public TransportKind transport = TransportKind.AUTO;
        public int ioThreads = Math.max(2, Runtime.getRuntime().availableProcessors());
        public int natsDispatchers = 4;
        public int maxFrameBytes = 64 * 1024;
        public int heartbeatMs = 15_000;
        public int idleTimeoutMs = 45_000;
        public int authTimeoutMs = 10_000;
        public int requestTimeoutMs = 3_000;
        public int resumeBufferEvents = 256;
        public long resumeRetentionMs = 60_000;
        public int sweepIntervalMs = 1_000;
        public int writeLowWatermark = 32 * 1024;
        public int writeHighWatermark = 128 * 1024;
        public int slowClientGraceMs = 5_000;
        public int maxPendingWriteBytes = 2 * 1024 * 1024;
        public int rateBurst = 60;
        public int ratePerSecond = 30;
        public int maxRoomsPerSession = 16;
        /** Số kết nối WebSocket tối đa trên một gateway; vượt thì từ chối sau bắt tay. */
        public int maxConnections = 100_000;
        /** Số phiên tối đa của một tài khoản trên một gateway, tính cả phiên đang chờ nối lại. */
        public int maxSessionsPerUser = 8;
        public int drainWaitMs = 3_000;

        Builder(String natsUrl, JWKSet jwks) {
            this.natsUrl = natsUrl;
            this.jwks = jwks;
        }

        public GatewayConfig build() {
            return new GatewayConfig(gatewayId, bindHost, port, natsUrl, jwks, issuer, audience, jwtSkewMs, transport,
                    ioThreads, natsDispatchers, maxFrameBytes, heartbeatMs, idleTimeoutMs, authTimeoutMs,
                    requestTimeoutMs, resumeBufferEvents, resumeRetentionMs, sweepIntervalMs, writeLowWatermark,
                    writeHighWatermark, slowClientGraceMs, maxPendingWriteBytes, rateBurst, ratePerSecond,
                    maxRoomsPerSession, maxConnections, maxSessionsPerUser, drainWaitMs);
        }
    }
}
