package bzn.wallet.api;

import java.util.UUID;

/**
 * Mã tài khoản tất định (khớp hàm SQL {@code bzn_wallet_account_id}): 16 bit loại, 32 bit 0, 16 bit tiền tệ, rồi 64
 * bit mã chủ. Phân vùng logic = mã chủ mod 1.024.
 */
public final class AccountIds {

    public static final int PLAYER = 1;
    public static final int HOUSE = 2;
    public static final int JACKPOT = 3;
    public static final int FEE = 4;
    public static final int PROMO = 5;
    public static final int EXTERNAL = 6;
    public static final int CLEARING = 7;
    public static final int ESCROW = 8;
    public static final int PARTITIONS = 1024;

    private AccountIds() {
    }

    public static UUID of(int kind, long ref, int currency) {
        return new UUID(((long) kind << 48) | (currency & 0xFFFFL), ref);
    }

    public static UUID player(long userId, int currency) {
        return of(PLAYER, userId, currency);
    }

    public static UUID house(long game, int currency) {
        return of(HOUSE, game, currency);
    }

    public static UUID jackpot(long pot, int currency) {
        return of(JACKPOT, pot, currency);
    }

    public static UUID external(long gateway, int currency) {
        return of(EXTERNAL, gateway, currency);
    }

    public static int partition(long ref) {
        return (int) Math.floorMod(ref, (long) PARTITIONS);
    }
}
