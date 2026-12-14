package sample;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.TableRules;

/** Ví dụ độc lập. Mã lớn hơn thắng. Không nhận thông tin người chơi hay số dư. */
public final class HighChoiceModule implements GameModule, TableRules {
    @Override
    public String id() {
        return "high-choice";
    }

    @Override
    public TableRules create(Context context) {
        return new HighChoiceModule();
    }

    @Override
    public Winner winner(int first, int second) {
        if (first == second) return Winner.DRAW;
        return first > second ? Winner.FIRST : Winner.SECOND;
    }
}
