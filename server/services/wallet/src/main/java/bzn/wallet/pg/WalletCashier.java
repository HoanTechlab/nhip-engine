package bzn.wallet.pg;

import bzn.core.id.Uuid7;
import bzn.wallet.api.AccountIds;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Ghi sổ phía máy chủ sau khi hệ thống thu chi đã xác thực nghiệp vụ và lưu mã yêu cầu bền.
 * Không nhận dữ liệu trực tiếp từ người chơi, không gửi tiền tới nhà cung cấp.
 * Sau khi mất phản hồi, chỉ truy vấn hoặc gửi lại đúng lệnh, đúng mã.
 */
public final class WalletCashier {
    public record Order(UUID id, long player, int currency, long gateway, long amount) {
        public Order {
            if (id == null || !Uuid7.isV7(id) || player <= 0 || currency < 1 || currency > 2
                    || gateway <= 0 || amount <= 0) {
                throw new IllegalArgumentException("Lệnh thu chi không hợp lệ");
            }
        }
    }

    private final PgWalletService wallet;
    private final WalletTransfers transfers;

    public WalletCashier(PgWalletService wallet) {
        this.wallet = wallet;
        transfers = new WalletTransfers(wallet);
    }

    public CompletableFuture<WalletResult> deposit(Order order) {
        return wallet.submit(new WalletRequest.Credit(order.id(), order.player(), order.currency(),
                AccountIds.external(order.gateway(), order.currency()), order.amount()));
    }

    /** Gọi trên luồng nghiệp vụ thu chi, ngoài vòng lặp trò chơi. Chủ cũ bị rào như khi chuyển tiền. */
    public WalletResult withdraw(Order order) throws SQLException {
        try (var c = wallet.dataSource().getConnection()) {
            c.setAutoCommit(false);
            transfers.fence(c, AccountIds.partition(order.player()));
            WalletResult result;
            try (var call = c.prepareStatement("SELECT * FROM bzn_wallet_withdraw(?,?,?,?,?)")) {
                call.setObject(1, order.id());
                call.setLong(2, order.player());
                call.setInt(3, order.currency());
                call.setLong(4, order.gateway());
                call.setLong(5, order.amount());
                try (var row = call.executeQuery()) {
                    if (!row.next()) throw new SQLException("Thiếu kết quả rút tiền");
                    var status = switch (row.getInt(1)) {
                        case 0 -> WalletStatus.OK;
                        case 1 -> WalletStatus.DUPLICATE;
                        case 2 -> WalletStatus.INSUFFICIENT_FUNDS;
                        case 3 -> WalletStatus.MISMATCH;
                        case 8 -> WalletStatus.NO_ACCOUNT;
                        case 9 -> WalletStatus.TX_EXPIRED;
                        default -> throw new SQLException("Mã kết quả rút tiền không hợp lệ");
                    };
                    int code = row.getInt(2);
                    result = new WalletResult(status, row.wasNull() ? null : TxState.ofCode(code),
                            row.getLong(3), row.getLong(4), row.getLong(5));
                }
            }
            try {
                c.commit();
            } catch (SQLException e) {
                // Không suy đoán giao dịch bị hủy khi mất phản hồi sau COMMIT.
                System.getLogger(WalletCashier.class.getName()).log(System.Logger.Level.WARNING,
                        "Chưa xác định kết quả rút, trạng thái SQL {0}", e.getSQLState());
                return WalletResult.of(WalletStatus.OUTCOME_UNKNOWN);
            }
            return result;
        }
    }
}
