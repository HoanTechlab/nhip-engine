package bzn.wallet.pg;

import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * Phép thử ghi nối tiếp trên PostgreSQL riêng. Một chủ ghi một lô kèm số thứ tự trong một lần commit.
 * Bản tạm không phục vụ đọc. Nếu không chắc đã ghi thì bỏ bản tạm, dừng và dựng lại từ DB.
 */
final class LabJournal implements AutoCloseable {
    private record Call(WalletRequest request, CompletableFuture<WalletResult> reply) {}
    private static final String APPEND = """
            WITH fence AS (
                UPDATE wallet_lab.head SET seq=seq+1
                WHERE trial=? AND owner_epoch=? AND seq=? RETURNING trial, owner_epoch, seq
            )
            INSERT INTO wallet_lab.batches SELECT trial, owner_epoch, seq, ? FROM fence
            """;
    private final ArrayBlockingQueue<Call> queue = new ArrayBlockingQueue<>(1024);
    private final LabBatch codec = new LabBatch();
    private final Connection db;
    private final int trial;
    private final long epoch;
    private final LabLedger ledger;
    private long sequence;
    private volatile boolean closed;
    private Thread writer;
    private volatile Throwable failure;

    private static void check(Connection c) throws SQLException {
        try (var st = c.createStatement(); var rs = st.executeQuery("""
                SELECT current_database()='bzn_wallet_lab' AND NOT pg_is_in_recovery()
                    AND current_setting('synchronous_commit')='on' AND current_setting('fsync')='on'
                    AND current_setting('full_page_writes')='on'
                """)) {
            if (!c.getAutoCommit() || !rs.next() || !rs.getBoolean(1)) {
                throw new IllegalStateException("Cần DB bzn_wallet_lab riêng và PostgreSQL ghi bền");
            }
        }
    }

    static void initialize(WalletDb source, long first, int players, long initial) throws SQLException {
        try (Connection c = source.connect(); var st = c.createStatement()) {
            check(c);
            c.setAutoCommit(false);
            st.execute("CREATE SCHEMA wallet_lab");
            st.execute("""
                    CREATE TABLE wallet_lab.head (
                        trial int PRIMARY KEY, owner_epoch bigint NOT NULL DEFAULT 0, seq bigint NOT NULL DEFAULT 0,
                        first_user bigint NOT NULL, players int NOT NULL, initial bigint NOT NULL
                    )
                    """);
            st.execute("""
                    CREATE TABLE wallet_lab.batches (
                        trial int REFERENCES wallet_lab.head, owner_epoch bigint NOT NULL, seq bigint NOT NULL,
                        body bytea NOT NULL, PRIMARY KEY(trial,seq)
                    )
                    """);
            try (var ps = c.prepareStatement("""
                    INSERT INTO wallet_lab.head (trial,first_user,players,initial)
                    SELECT i,?,?,? FROM generate_series(1,2) i
                    """)) {
                ps.setLong(1, first);
                ps.setInt(2, players);
                ps.setLong(3, initial);
                ps.executeUpdate();
            }
            c.commit();
        }
    }

    static LabJournal recover(WalletDb source, int trial) throws SQLException {
        Connection c = source.connect();
        try {
            return new LabJournal(c, trial);
        } catch (SQLException | RuntimeException | Error e) {
            c.close();
            throw e;
        }
    }

    private LabJournal(Connection c, int trial) throws SQLException {
        this.db = c;
        this.trial = trial;
        check(c);
        try (var ps = c.prepareStatement("""
                UPDATE wallet_lab.head SET owner_epoch=owner_epoch+1 WHERE trial=?
                RETURNING owner_epoch, seq, first_user, players, initial
                """)) {
            ps.setInt(1, trial);
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalArgumentException("Không có lượt thử");
                epoch = rs.getLong(1);
                sequence = rs.getLong(2);
                ledger = new LabLedger(rs.getLong(3), rs.getInt(4), rs.getLong(5));
            }
        }
        long seen = 0;
        long lastEpoch = 0;
        c.setAutoCommit(false);
        try (var ps = c.prepareStatement("""
                SELECT seq,owner_epoch,body FROM wallet_lab.batches WHERE trial=? ORDER BY seq
                """)) {
            ps.setInt(1, trial);
            ps.setFetchSize(128);
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    long owner = rs.getLong(2);
                    if (rs.getLong(1) != ++seen || owner < 1 || owner < lastEpoch || owner >= epoch) {
                        throw new IllegalStateException("Sai thứ tự hoặc chủ ghi");
                    }
                    lastEpoch = owner;
                    codec.replay(rs.getBytes(3), trial, seen, owner, ledger);
                }
            }
        }
        if (seen != sequence) throw new IllegalStateException("Thiếu lô đã ghi");
        c.commit();
        c.setAutoCommit(true);
    }

    LabLedger recovered() {
        if (writer != null) throw new IllegalStateException("Không đọc bản tạm khi đang ghi");
        return ledger;
    }

    long batches() { return sequence; }

    synchronized void start(int batch, int lingerMicros, Runnable afterCommit) {
        if (closed || writer != null || batch < 1 || batch > LabBatch.MAX || lingerMicros < 0 || lingerMicros > 2000) {
            throw new IllegalArgumentException();
        }
        writer = Thread.ofPlatform().name("lab-writer").start(() -> write(batch, lingerMicros, afterCommit));
    }

    synchronized CompletableFuture<WalletResult> submit(WalletRequest request) {
        if (!LabLedger.supports(request)) return CompletableFuture.completedFuture(WalletResult.of(WalletStatus.INVALID));
        if (writer == null || closed) return CompletableFuture.completedFuture(WalletResult.of(WalletStatus.NOT_OWNER));
        var reply = new CompletableFuture<WalletResult>();
        if (!queue.offer(new Call(request, reply))) reply.complete(WalletResult.of(WalletStatus.OVERLOADED));
        return reply;
    }

    private void write(int batch, int lingerMicros, Runnable afterCommit) {
        var pending = new ArrayList<Call>(batch);
        var results = new WalletResult[batch];
        WalletStatus aborted = WalletStatus.OUTCOME_UNKNOWN;
        try (PreparedStatement ps = db.prepareStatement(APPEND)) {
            while (!closed || !queue.isEmpty()) {
                Call first = queue.poll(25, TimeUnit.MILLISECONDS);
                if (first == null) continue;
                pending.add(first);
                if (lingerMicros > 0 && queue.size() + 1 < batch) LockSupport.parkNanos(lingerMicros * 1000L);
                queue.drainTo(pending, batch - 1);
                codec.begin(trial, Math.incrementExact(sequence), epoch, pending.size());
                for (int i = 0; i < pending.size(); i++) {
                    WalletRequest request = pending.get(i).request;
                    results[i] = ledger.apply(request);
                    codec.append(request, results[i]);
                }
                ps.setInt(1, trial);
                ps.setLong(2, epoch);
                ps.setLong(3, sequence);
                ps.setBytes(4, codec.finish(ledger));
                if (ps.executeUpdate() != 1) {
                    aborted = WalletStatus.NOT_OWNER;
                    throw new IllegalStateException("Đã mất quyền ghi");
                }
                sequence++;
                afterCommit.run();
                for (int i = 0; i < pending.size(); i++) pending.get(i).reply.complete(results[i]);
                pending.clear();
            }
        } catch (Exception e) {
            failure = e;
        } finally {
            synchronized (this) {
                closed = true;
            }
            for (var call : pending) call.reply.complete(WalletResult.of(aborted));
            for (Call call; (call = queue.poll()) != null;) call.reply.complete(WalletResult.of(WalletStatus.NOT_OWNER));
        }
    }

    void checkWriter() {
        if (failure != null) throw new IllegalStateException("Luồng ghi ví thử dừng", failure);
    }

    @Override public void close() throws SQLException {
        synchronized (this) {
            closed = true;
        }
        boolean interrupted = false;
        if (writer != null) {
            while (writer.isAlive()) {
                try {
                    writer.join();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
        db.close();
    }
}
