package bzn.wallet.api;

import java.util.UUID;

/**
 * Lệnh gửi Wallet Service. Mọi mã là UUIDv7 (ADR-0009). Lệnh được định tuyến theo {@code userId} tới chủ phân vùng.
 */
public sealed interface WalletRequest {

    UUID txId();

    long userId();

    /** Giữ tạm tiền cược (pha 1). {@code expiresAtMillis}: lưới an toàn (hạn chốt của ván + 24 giờ). */
    record Hold(UUID txId, long userId, int currency, long game, long amount, long expiresAtMillis)
            implements WalletRequest {
    }

    /** Chốt khoản giữ và trả thưởng (nhà cái → người chơi, mã dẫn xuất "win") trong một transaction. */
    record Settle(UUID txId, long userId, long payout) implements WalletRequest {
    }

    /** Huỷ theo mã gốc: void khoản đang giữ, hoặc để bia mộ nếu mã chưa từng tới. */
    record Cancel(UUID txId, long userId) implements WalletRequest {
    }

    /** Chuyển một pha từ tài khoản cộng dồn (nhà cái, bên ngoài) sang người chơi. */
    record Credit(UUID txId, long userId, int currency, UUID fromAccount, long amount) implements WalletRequest {
    }

    /** Lượt chơi tức thời: trừ cược + cộng thưởng + đóng góp hũ, một lô nguyên tử; chống trùng theo actionId. */
    record Spin(UUID actionId, UUID txId, long userId, int currency, long game, long pot, long bet, long win,
                long contribution, boolean jackpot) implements WalletRequest {

        public Spin(UUID actionId, UUID txId, long userId, int currency, long game, long pot, long bet, long win,
                    long contribution) {
            this(actionId, txId, userId, currency, game, pot, bet, win, contribution, false);
        }
    }
}
