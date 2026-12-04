package bzn.testkit.dst;

/**
 * Nút trong mô phỏng. Khi chết, mọi trạng thái trong bộ nhớ và hẹn giờ đang chờ bị bỏ (theo số lần khởi động);
 * khi khởi động lại, {@link #onStart()} phải dựng lại trạng thái từ nơi lưu bền.
 */
public abstract class SimNode {

    protected final Simulation sim;
    protected final SimNetwork net;
    protected final String id;
    private int incarnation;
    private boolean up;
    private DbClient dbClient;

    protected SimNode(Simulation sim, SimNetwork net, String id) {
        this.sim = sim;
        this.net = net;
        this.id = id;
    }

    public String id() {
        return id;
    }

    public boolean isUp() {
        return up;
    }

    public final void start() {
        up = true;
        net.register(id, this::dispatch);
        onStart();
    }

    public final void crash() {
        if (!up) {
            return;
        }
        up = false;
        incarnation++;
        net.markDown(id);
        if (dbClient != null) {
            dbClient.reset();
        }
        onCrash();
    }

    /** Hẹn giờ chỉ chạy nếu node vẫn sống và chưa khởi động lại. */
    protected final void after(long delayMillis, String label, Runnable action) {
        int inc = incarnation;
        sim.schedule(delayMillis, id + ":" + label, () -> {
            if (up && incarnation == inc) {
                action.run();
            }
        });
    }

    protected final void send(String to, Object payload) {
        net.send(id, to, payload);
    }

    protected final DbClient db(String dbNode) {
        if (dbClient == null) {
            dbClient = new DbClient(this, dbNode);
        }
        return dbClient;
    }

    private void dispatch(Message m) {
        if (m.payload() instanceof SimDb.Response r && dbClient != null) {
            dbClient.onResponse(r);
        } else {
            onMessage(m);
        }
    }

    protected void onStart() {
    }

    /** Bỏ mọi trạng thái trong bộ nhớ. */
    protected void onCrash() {
    }

    protected abstract void onMessage(Message m);
}
