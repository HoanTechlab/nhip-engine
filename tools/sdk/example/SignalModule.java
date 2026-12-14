package sample;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.StateRules;

/** Ví dụ tối thiểu. Mỗi lượt đảo trạng thái một trong tám đèn chung. */
public final class SignalModule implements GameModule {
    @Override
    public String id() {
        return "signals";
    }

    @Override
    public StateRules create(Context context) {
        return new Lights();
    }

    private static final class Lights implements StateRules {
        @Override
        public byte[] initialState() {
            return new byte[1];
        }

        @Override
        public Transition apply(byte[] state, long userId, int command, byte[] payload) {
            if (userId <= 0 || command != 1 || payload.length != 1 || Byte.toUnsignedInt(payload[0]) >= 8) {
                throw new IllegalArgumentException("Cần chỉ số đèn từ 0 đến 7");
            }
            byte[] next = {(byte) (state[0] ^ (1 << payload[0]))};
            return new Transition(next, next.clone());
        }

        @Override
        public byte[] view(byte[] state) {
            return state.clone();
        }
    }
}
