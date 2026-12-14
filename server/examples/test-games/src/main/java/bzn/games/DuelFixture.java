package bzn.games;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.StateRules;

/** Phòng thử chỉ dùng luồng bàn. Không đưa lựa chọn riêng vào trạng thái phát chung. */
public final class DuelFixture implements GameModule, StateRules {
    @Override
    public String id() {
        return "test-duel";
    }

    @Override
    public StateRules create(Context context) {
        return new DuelFixture();
    }

    @Override
    public byte[] initialState() {
        return new byte[] {0};
    }

    @Override
    public Transition apply(byte[] state, long userId, int command, byte[] payload) {
        throw new IllegalArgumentException("Dùng lệnh bàn");
    }

    @Override
    public byte[] view(byte[] state) {
        return new byte[] {0};
    }
}
