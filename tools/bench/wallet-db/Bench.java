import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Wallet betWin load driver: same harness for MySQL and PostgreSQL. */
public class Bench {
    public static void main(String[] a) throws Exception {
        String db = a[0], url = a[1], user = a[2], pass = a[3];
        int users = Integer.parseInt(a[4]), threads = Integer.parseInt(a[5]);
        int seconds = Integer.parseInt(a[6]), warmup = Integer.parseInt(a[7]);
        String label = a.length > 8 ? a[8] : "";
        boolean client = a.length > 9 && a[9].equals("client");
        boolean my = db.equals("mysql");
        String sql = my ? "CALL bet_win(?,?,?,?)" : "SELECT bet_win(?,?,?,?)";
        AtomicLong txSeq = new AtomicLong(System.currentTimeMillis() * 1000L);
        long[] before = invariant(url, user, pass, my);
        AtomicBoolean measuring = new AtomicBoolean(false), stop = new AtomicBoolean(false);
        AtomicLong errors = new AtomicLong();
        List<long[]> lat = Collections.synchronizedList(new ArrayList<>());
        long[] counts = new long[threads];
        ExecutorService ex = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            final int id = t;
            ex.submit(() -> {
                long[] buf = new long[1 << 16]; int n = 0;
                try (Connection c = DriverManager.getConnection(url, user, pass)) {
                    c.setAutoCommit(true);
                    PreparedStatement ps = c.prepareStatement(sql);
                    ClientTx ctx = client ? new ClientTx(c, my) : null;
                    ThreadLocalRandom r = ThreadLocalRandom.current();
                    ready.countDown();
                    while (!stop.get()) {
                        long tx = txSeq.incrementAndGet(), uid = 1 + r.nextInt(users), win = r.nextInt(100) < 40 ? 2000 : 0;
                        long s = System.nanoTime();
                        try {
                            if (client) ctx.betWin(tx, uid, 1000, win);
                            else {
                                ps.setLong(1, tx); ps.setLong(2, uid); ps.setLong(3, 1000); ps.setLong(4, win);
                                if (my) ps.execute(); else { try (ResultSet rs = ps.executeQuery()) { rs.next(); } }
                            }
                        }
                        catch (SQLException e) { errors.incrementAndGet(); try { if (client) c.rollback(); } catch (SQLException ignore) {} continue; }
                        long d = System.nanoTime() - s;
                        if (measuring.get()) {
                            if (n == buf.length) buf = Arrays.copyOf(buf, n * 2);
                            buf[n++] = d; counts[id]++;
                        }
                    }
                } catch (Exception e) { e.printStackTrace(); }
                lat.add(Arrays.copyOf(buf, n));
                return null;
            });
        }
        ready.await();
        Thread.sleep(warmup * 1000L);
        measuring.set(true);
        long t0 = System.nanoTime();
        Thread.sleep(seconds * 1000L);
        measuring.set(false);
        long t1 = System.nanoTime();
        stop.set(true);
        ex.shutdown(); ex.awaitTermination(60, TimeUnit.SECONDS);
        long total = Arrays.stream(counts).sum();
        long[] all = lat.stream().flatMapToLong(Arrays::stream).sorted().toArray();
        double secs = (t1 - t0) / 1e9;
        long[] after = invariant(url, user, pass, my);
        boolean ok = (after[0] - before[0]) == (after[1] - before[1]) && (after[2] - before[2]) == (after[3] - before[3]);
        System.out.printf(Locale.ROOT, "%s%s db=%s users=%d threads=%d tps=%.0f p50=%.2fms p95=%.2fms p99=%.2fms p999=%.2fms max=%.1fms errors=%d invariant=%s%n",
            label, client ? "[client]" : "[proc]", db, users, threads, total / secs, pct(all, 50), pct(all, 95), pct(all, 99), pct(all, 99.9),
            all.length == 0 ? 0 : all[all.length - 1] / 1e6, errors.get(), ok ? "OK" : "FAIL " + Arrays.toString(before) + Arrays.toString(after));
        System.exit(0);
    }
    /** Same operation as the procedure, issued statement by statement from the application, then COMMIT. */
    static final class ClientTx {
        final Connection c; final boolean my;
        final PreparedStatement ins, sel, upd, led, out, fin;
        ClientTx(Connection c, boolean my) throws SQLException {
            this.c = c; this.my = my; c.setAutoCommit(false);
            ins = c.prepareStatement(my ? "INSERT INTO wallet_tx (tx_id,user_id,kind,bet,win,status) VALUES (?,?,1,?,?,0)"
                                        : "INSERT INTO wallet_tx (tx_id,user_id,kind,bet,win,status) VALUES (?,?,1,?,?,0) ON CONFLICT (tx_id) DO NOTHING");
            sel = my ? c.prepareStatement("SELECT balance, version FROM account WHERE user_id = ? FOR UPDATE") : null;
            upd = c.prepareStatement(my ? "UPDATE account SET balance = ?, version = ? WHERE user_id = ?"
                                        : "UPDATE account SET balance = balance - ? + ?, version = version + 1 WHERE user_id = ? AND balance >= ? RETURNING balance, version");
            led = c.prepareStatement("INSERT INTO ledger_entry (tx_id,user_id,amount,balance_after,version) VALUES (?,?,?,?,?)");
            out = c.prepareStatement("INSERT INTO outbox (user_id,balance,version) VALUES (?,?,?)");
            fin = c.prepareStatement("UPDATE wallet_tx SET status = 1, balance_after = ?, version = ? WHERE tx_id = ?");
        }
        void betWin(long tx, long uid, long bet, long win) throws SQLException {
            ins.setLong(1, tx); ins.setLong(2, uid); ins.setLong(3, bet); ins.setLong(4, win);
            if (ins.executeUpdate() == 0) { c.rollback(); return; }          // duplicate txId: idempotent no-op
            long bal, ver;
            if (my) {
                sel.setLong(1, uid);
                try (ResultSet rs = sel.executeQuery()) { rs.next(); bal = rs.getLong(1); ver = rs.getLong(2); }
                if (bal < bet) { c.rollback(); return; }
                bal = bal - bet + win; ver = ver + 1;
                upd.setLong(1, bal); upd.setLong(2, ver); upd.setLong(3, uid); upd.executeUpdate();
            } else {
                upd.setLong(1, bet); upd.setLong(2, win); upd.setLong(3, uid); upd.setLong(4, bet);
                try (ResultSet rs = upd.executeQuery()) { if (!rs.next()) { c.rollback(); return; } bal = rs.getLong(1); ver = rs.getLong(2); }
            }
            led.setLong(1, tx); led.setLong(2, uid); led.setLong(3, win - bet); led.setLong(4, bal); led.setLong(5, ver); led.executeUpdate();
            out.setLong(1, uid); out.setLong(2, bal); out.setLong(3, ver); out.executeUpdate();
            fin.setLong(1, bal); fin.setLong(2, ver); fin.setLong(3, tx); fin.executeUpdate();
            c.commit();
        }
    }
    static double pct(long[] s, double p) { if (s.length == 0) return 0; int i = (int) Math.min(s.length - 1, Math.ceil(p / 100.0 * s.length) - 1); return s[Math.max(0, i)] / 1e6; }
    /** [sum(balance), sum(ledger.amount), done tx, ledger rows] */
    static long[] invariant(String url, String u, String p, boolean my) throws SQLException {
        try (Connection c = DriverManager.getConnection(url, u, p); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT (SELECT SUM(balance) FROM account), (SELECT COALESCE(SUM(amount),0) FROM ledger_entry),"
                 + " (SELECT COUNT(*) FROM wallet_tx WHERE status = 1), (SELECT COUNT(*) FROM ledger_entry)")) {
            rs.next();
            return new long[] { rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4) };
        }
    }
}
