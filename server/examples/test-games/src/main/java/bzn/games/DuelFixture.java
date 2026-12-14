package bzn.games;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.TableRules;

/** Một lựa chọn thắng một, thua một. Thứ tự là đá, giấy, kéo. */
public final class DuelFixture implements GameModule, TableRules {
    @Override
    public String id() {
        return "test-duel";
    }

    @Override
    public TableRules create(Context context) {
        return new DuelFixture();
    }

    @Override
    public Winner winner(int firstChoice, int secondChoice) {
        if (firstChoice == secondChoice) return Winner.DRAW;
        return Math.floorMod(firstChoice - secondChoice, 3) == 1 ? Winner.FIRST : Winner.SECOND;
    }
}
