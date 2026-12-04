package bzn.testkit.dst;

import bzn.core.time.Clock;

/** Đồng hồ của một node trong mô phỏng; độ lệch đổi được để thử lỗi lệch đồng hồ. */
public final class SimClock implements Clock {

    private final Simulation sim;
    private long skewMillis;

    SimClock(Simulation sim, long skewMillis) {
        this.sim = sim;
        this.skewMillis = skewMillis;
    }

    @Override
    public long millis() {
        return sim.now() + skewMillis;
    }

    public void setSkew(long skewMillis) {
        this.skewMillis = skewMillis;
    }
}
