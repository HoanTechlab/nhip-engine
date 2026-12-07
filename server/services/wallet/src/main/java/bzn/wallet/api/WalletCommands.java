package bzn.wallet.api;

import java.util.concurrent.CompletableFuture;

/** Đường gửi lệnh ví dành cho game node, dùng được trong cùng JVM hoặc qua NATS. */
@FunctionalInterface
public interface WalletCommands {

    CompletableFuture<WalletResult> submit(WalletRequest request);
}
