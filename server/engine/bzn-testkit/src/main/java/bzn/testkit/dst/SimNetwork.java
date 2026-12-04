package bzn.testkit.dst;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Mạng giả: độ trễ ngẫu nhiên, mất gói, gói rất chậm, gói lặp, chia cắt mạng, node chết.
 * Gói đã gửi trước khi node gửi chết vẫn tới nơi (đã rời khỏi máy).
 */
public final class SimNetwork {

    /** Cấu hình lỗi mạng. Xác suất trong [0, 1]. */
    public record Config(long minLatencyMs, long maxLatencyMs, double dropRate, double slowRate, long slowMinMs,
                         long slowMaxMs, double duplicateRate) {

        public static Config reliable() {
            return new Config(1, 5, 0, 0, 0, 0, 0);
        }

        public static Config lossy() {
            return new Config(1, 20, 0.01, 0.02, 200, 2_500, 0.005);
        }
    }

    private final Simulation sim;
    private Config config;
    private final Map<String, Consumer<Message>> handlers = new TreeMap<>();
    private final Set<String> down = new TreeSet<>();
    private final Set<String> cuts = new TreeSet<>();

    public SimNetwork(Simulation sim, Config config) {
        this.sim = sim;
        this.config = config;
    }

    public void setConfig(Config config) {
        this.config = config;
    }

    public void register(String node, Consumer<Message> handler) {
        handlers.put(node, handler);
        down.remove(node);
    }

    public void markDown(String node) {
        down.add(node);
    }

    public boolean isDown(String node) {
        return down.contains(node);
    }

    public void partition(String a, String b) {
        cuts.add(pair(a, b));
    }

    public void heal(String a, String b) {
        cuts.remove(pair(a, b));
    }

    public void healAll() {
        cuts.clear();
    }

    public void send(String from, String to, Object payload) {
        if (down.contains(from)) {
            return;
        }
        Message m = new Message(from, to, payload, sim.now());
        if (cuts.contains(pair(from, to)) || sim.chance(config.dropRate())) {
            sim.trace().record(sim.now(), "drop " + from + "->" + to + " " + payload);
            return;
        }
        deliverLater(m);
        if (sim.chance(config.duplicateRate())) {
            deliverLater(m);
        }
    }

    private void deliverLater(Message m) {
        long delay = sim.chance(config.slowRate())
                ? sim.between(config.slowMinMs(), config.slowMaxMs())
                : sim.between(config.minLatencyMs(), config.maxLatencyMs());
        sim.schedule(delay, "deliver " + m.from() + "->" + m.to() + " " + m.payload(), () -> deliver(m));
    }

    private void deliver(Message m) {
        Consumer<Message> h = handlers.get(m.to());
        if (h == null || down.contains(m.to()) || cuts.contains(pair(m.from(), m.to()))) {
            return;
        }
        h.accept(m);
    }

    private static String pair(String a, String b) {
        return a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a;
    }
}
