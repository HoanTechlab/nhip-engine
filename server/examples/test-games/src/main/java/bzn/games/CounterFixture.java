package bzn.games;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.StateRules;
import java.nio.ByteBuffer;

/** Chứng minh đường lệnh tùy chỉnh và khôi phục dữ liệu nhị phân, không có khoản tiền nào. */
public final class CounterFixture implements GameModule, StateRules {
    @Override
    public String id() {
        return "test-counter";
    }

    @Override
    public StateRules create(Context context) {
        return new CounterFixture();
    }

    @Override
    public byte[] initialState() {
        return new byte[Long.BYTES];
    }

    @Override
    public Transition apply(byte[] state, long userId, int command, byte[] payload) {
        if (command != 1 || payload.length != 1 || payload[0] <= 0) {
            throw new IllegalArgumentException("Cần một bước tăng từ 1 đến 127");
        }
        long next = Math.addExact(ByteBuffer.wrap(state).getLong(), payload[0]);
        byte[] reply = ByteBuffer.allocate(2 * Long.BYTES).putLong(userId).putLong(next).array();
        return new Transition(ByteBuffer.allocate(Long.BYTES).putLong(next).array(), reply);
    }

    @Override
    public byte[] view(byte[] state) {
        return state;
    }
}
