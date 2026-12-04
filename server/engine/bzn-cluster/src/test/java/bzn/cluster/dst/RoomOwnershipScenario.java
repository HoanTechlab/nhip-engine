package bzn.cluster.dst;

import bzn.testkit.dst.Dst;
import bzn.testkit.dst.Dst.Outcome;
import bzn.testkit.dst.InvariantViolation;
import bzn.testkit.dst.SimDb;
import bzn.testkit.dst.SimNetwork;
import bzn.testkit.dst.Simulation;
import bzn.testkit.wallet.FakeWalletBook;
import java.util.ArrayList;
import java.util.List;

/**
 * T-S1-6: nhiều node giành/giữ/trao phòng bằng {@code NodeAgent} và {@code RoomHost} thật; DB giả mô hình các hàm SQL
 * journal; ví giả ở "ô khác"; người chơi gửi lại cùng actionId; nhịp ván khoá cược và mở ván.
 * Lỗi đưa vào trong giai đoạn hỗn loạn: node chết rồi sống lại, chia cắt mạng (node ↔ DB/ví/người chơi, làm lease
 * hết hạn trong khi node cũ vẫn chạy), DB chậm (hết giờ → không rõ kết quả), mạng mất/chậm/lặp gói. Sau đó là giai
 * đoạn yên để kiểm mọi thứ hội tụ. Bất biến: xem {@link Checker}.
 */
final class RoomOwnershipScenario implements Dst.Scenario<RoomOwnershipScenario.Config> {

    /** Lỗi cài cố ý để chứng minh bộ kiểm bắt được. */
    enum Bug { NONE, NO_TOMBSTONE, UNCHECKED_APPEND }

    record Config(Bug bug, int nodes, int rooms, long chaosMs, long betEveryMs, boolean crashes, boolean partitions,
                  boolean slowDb, SimNetwork.Config network) {

        static Config defaults(Bug bug) {
            return new Config(bug, 3, 4, 8_000, 25, true, true, true, SimNetwork.Config.lossy());
        }

        List<Config> smaller() {
            List<Config> out = new ArrayList<>();
            if (chaosMs > 1_000) {
                out.add(new Config(bug, nodes, rooms, chaosMs / 2, betEveryMs, crashes, partitions, slowDb, network));
            }
            if (nodes > 2) {
                out.add(new Config(bug, nodes - 1, rooms, chaosMs, betEveryMs, crashes, partitions, slowDb, network));
            }
            if (rooms > 1) {
                out.add(new Config(bug, nodes, rooms - 1, chaosMs, betEveryMs, crashes, partitions, slowDb, network));
            }
            if (crashes) {
                out.add(new Config(bug, nodes, rooms, chaosMs, betEveryMs, false, partitions, slowDb, network));
            }
            if (partitions) {
                out.add(new Config(bug, nodes, rooms, chaosMs, betEveryMs, crashes, false, slowDb, network));
            }
            if (slowDb) {
                out.add(new Config(bug, nodes, rooms, chaosMs, betEveryMs, crashes, partitions, false, network));
            }
            if (network.dropRate() > 0 || network.duplicateRate() > 0 || network.slowRate() > 0) {
                out.add(new Config(bug, nodes, rooms, chaosMs, betEveryMs, crashes, partitions, slowDb,
                        SimNetwork.Config.reliable()));
            }
            return out;
        }
    }

    static final long START_MILLIS = 1_764_806_400_000L;
    static final long CALM_MS = 8_000;
    static final long DRAIN_MS = 3_000;
    static final int USERS = 20;

    private Stats lastStats;

    Stats lastStats() {
        return lastStats;
    }

    @Override
    public Outcome run(long seed, Config config) {
        Simulation sim = new Simulation(seed, START_MILLIS);
        SimNetwork net = new SimNetwork(sim, config.network());
        Env env = new Env(config.bug() == Bug.UNCHECKED_APPEND ? SimJournal.AppendMode.UNCHECKED
                : SimJournal.AppendMode.CHECKED);
        List<String> nodeIds = new ArrayList<>();
        for (int i = 1; i <= config.nodes(); i++) {
            nodeIds.add("n" + i);
        }
        List<Long> roomIds = new ArrayList<>();
        for (long r = 1; r <= config.rooms(); r++) {
            roomIds.add(r);
        }
        SimDb db = new SimDb(sim, net, "db");
        db.setProcessingDelay(0, 3);
        db.execNow(tx -> {
            SimJournal.setup(tx, nodeIds, roomIds);
            return null;
        });
        db.start();
        FakeWalletBook book = new FakeWalletBook(Players.INITIAL_BALANCE, config.bug() != Bug.NO_TOMBSTONE);
        Checker checker = new Checker(db, roomIds, book);
        new WalletNode(sim, net, book, checker, env).start();
        List<ClusterNode> nodes = new ArrayList<>();
        for (String id : nodeIds) {
            ClusterNode n = new ClusterNode(sim, net, id, env);
            nodes.add(n);
            n.start();
        }
        long chaosEnd = START_MILLIS + config.chaosMs();
        Players players = new Players(sim, net, nodeIds, roomIds, USERS, config.betEveryMs(), chaosEnd, checker, env);
        players.start();
        Croupier croupier = new Croupier(sim, net, nodeIds, roomIds);
        croupier.start();
        scheduleFaults(sim, net, db, nodes, config, env);

        InvariantViolation violation = null;
        try {
            sim.runFor(config.chaosMs(), checker::afterStep);
            // Giai đoạn yên: hết lỗi, mọi node sống lại; nhịp ván tiếp tục để các vé dở được giải quyết.
            net.healAll();
            net.setConfig(SimNetwork.Config.reliable());
            db.setProcessingDelay(0, 3);
            nodes.forEach(n -> {
                if (!n.isUp()) {
                    n.start();
                }
            });
            sim.runFor(CALM_MS, checker::afterStep);
            croupier.halt();
            sim.runFor(DRAIN_MS, checker::afterStep);
            checker.finalCheck(players);
        } catch (InvariantViolation v) {
            violation = v;
        }
        env.stats.seeds = 1;
        env.stats.steps = sim.steps();
        env.stats.lateHoldsBlocked = book.lateHoldsBlocked();
        lastStats = env.stats;
        return Outcome.of(sim, violation);
    }

    private static void scheduleFaults(Simulation sim, SimNetwork net, SimDb db, List<ClusterNode> nodes,
                                       Config config, Env env) {
        long end = config.chaosMs();
        if (config.crashes()) {
            for (long t = sim.between(500, 3_000); t < end; t += sim.between(1_000, 4_000)) {
                ClusterNode victim = nodes.get(sim.random().nextInt(nodes.size()));
                long down = sim.between(300, 3_000);
                sim.schedule(t, "crash " + victim.id(), () -> {
                    if (victim.isUp()) {
                        env.stats.crashes++;
                        victim.crash();
                    }
                });
                sim.schedule(t + down, "restart " + victim.id(), () -> {
                    if (!victim.isUp()) {
                        victim.start();
                    }
                });
            }
        }
        if (config.partitions()) {
            String[] peers = {"db", "wallet", "players", "croupier"};
            for (long t = sim.between(200, 2_000); t < end; t += sim.between(800, 3_000)) {
                String a = nodes.get(sim.random().nextInt(nodes.size())).id();
                String b = peers[sim.random().nextInt(peers.length)];
                long len = sim.between(300, 4_000);
                sim.schedule(t, "partition " + a + "|" + b, () -> {
                    env.stats.partitions++;
                    net.partition(a, b);
                });
                sim.schedule(t + len, "heal " + a + "|" + b, () -> net.heal(a, b));
            }
        }
        if (config.slowDb()) {
            for (long t = sim.between(500, 4_000); t < end; t += sim.between(2_000, 5_000)) {
                long len = sim.between(300, 2_000);
                sim.schedule(t, "db slow", () -> db.setProcessingDelay(50, 1_200));
                sim.schedule(t + len, "db fast", () -> db.setProcessingDelay(0, 3));
            }
        }
    }
}
