package bzn.cluster.dst;

/** Cấu hình dùng chung của một lần chạy. */
final class Env {
    final Stats stats = new Stats();
    final SimJournal.AppendMode appendMode;

    Env(SimJournal.AppendMode appendMode) {
        this.appendMode = appendMode;
    }
}
