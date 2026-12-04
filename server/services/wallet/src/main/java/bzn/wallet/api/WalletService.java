package bzn.wallet.api;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * API Wallet Service (kế hoạch 5.3). Không lộ CSDL bên dưới, để có thể đổi lõi sổ cái (PostgreSQL / TigerBeetle,
 * D-V2-4) mà bên gọi không đổi.
 */
public interface WalletService extends AutoCloseable {

    CompletableFuture<WalletResult> submit(WalletRequest request);

    /** Số dư mọi loại tiền của người chơi (dùng khi đồng bộ lại). */
    CompletableFuture<List<Balance>> balances(long userId);

    @Override
    void close();
}
