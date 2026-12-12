package bzn.wallet.api;

/** Kết quả kèm số dư sau lệnh (của tài khoản người chơi liên quan), nếu có. */
public record WalletResult(WalletStatus status, TxState state, long available, long held, long version,
                           long jackpot) {

    public WalletResult(WalletStatus status, TxState state, long available, long held, long version) {
        this(status, state, available, held, version, 0);
    }

    public static WalletResult of(WalletStatus status) {
        return new WalletResult(status, null, 0, 0, 0);
    }

    public boolean ok() {
        return status == WalletStatus.OK;
    }
}
