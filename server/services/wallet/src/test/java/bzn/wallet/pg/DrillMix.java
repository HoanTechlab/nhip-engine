package bzn.wallet.pg;

import static bzn.wallet.pg.WalletDb.CHIP;
import static bzn.wallet.pg.WalletDb.VND;

import java.util.SplittableRandom;

/** Mỗi nhóm 50 lượt có 35 lượt tức thời và 15 lượt giữ rồi chốt, mỗi loại dùng 80% VIN và 20% XU. */
enum DrillMix {
    SPIN_VIN(true, VND), SPIN_XU(true, CHIP), HOLD_VIN(false, VND), HOLD_XU(false, CHIP);

    final boolean spin;
    final int currency;

    DrillMix(boolean spin, int currency) {
        this.spin = spin;
        this.currency = currency;
    }

    static DrillMix of(boolean spin, int currency) {
        if (spin) return currency == VND ? SPIN_VIN : SPIN_XU;
        return currency == VND ? HOLD_VIN : HOLD_XU;
    }

    static DrillMix balanced(long sequence) {
        // 17 nguyên tố cùng nhau với 50. Đổi điểm bắt đầu theo nhóm nhưng giữ khả năng phát lại.
        int start = new SplittableRandom(sequence / 50).nextInt(50);
        int slot = (start + 17 * (int) (sequence % 50)) % 50;
        return of(slot < 35, slot % 5 == 0 ? CHIP : VND);
    }
}
