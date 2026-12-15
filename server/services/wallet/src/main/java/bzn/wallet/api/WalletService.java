package bzn.wallet.api;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * API Wallet Service (kế hoạch 5.3). Không lộ CSDL bên dưới, để có thể đổi lõi sổ cái (PostgreSQL / TigerBeetle,
 * D-V2-4) mà bên gọi không đổi.
 * Khi hàng đợi đọc số dư hoặc lịch sử đầy, kết quả thất bại với
 * {@link java.util.concurrent.RejectedExecutionException}. Bên gọi có thể thử lại sau.
 */
public interface WalletService extends WalletCommands, AutoCloseable {

    /** Số dư mọi loại tiền của người chơi (dùng khi đồng bộ lại). */
    CompletableFuture<List<Balance>> balances(long userId);

    record Entry(java.util.UUID transaction, long amount, long bookedAtMs) {}

    /** Trả tối đa 31 dòng để biết trang 30 dòng có còn tiếp không. */
    default CompletableFuture<List<Entry>> history(long userId, int currency, java.util.UUID before, java.util.UUID reference) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException());
    }

    @Override
    void close();
}
