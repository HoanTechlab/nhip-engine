package bzn.wallet.pg;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Bộ áp dụng cho các tài khoản cộng dồn thuộc phân vùng node này giữ (kế hoạch 5.1, 5.6): mỗi lần chạy, với từng tài
 * khoản, một transaction: kiểm epoch phân vùng (FOR SHARE), xoá từng bút toán chờ ({@code aggregate_pending}) và cộng
 * tổng vào số dư.
 */
final class Applier implements Runnable {

    private static final Logger LOG = Logger.getLogger(Applier.class.getName());

    private record Target(UUID account, int partition) {
    }

    private final PgWalletService service;

    Applier(PgWalletService service) {
        this.service = service;
    }

    @Override
    public void run() {
        Thread.currentThread().setName("wallet-applier");
        Connection c = null;
        List<Target> targets = List.of();
        long refreshAt = 0;
        while (service.running()) {
            try {
                if (c == null || c.isClosed()) {
                    c = service.dataSource().getConnection();
                    c.setAutoCommit(false);
                }
                long now = service.clock().millis();
                if (now >= refreshAt) {
                    targets = load(c);
                    refreshAt = now + 5_000;
                }
                for (Target t : targets) {
                    applyOne(c, t);
                }
                Thread.sleep(service.config().applierEveryMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (SQLException e) {
                if (service.running()) {
                    LOG.log(Level.WARNING, "applier", e);
                }
                PgWalletService.closeQuietly(c);
                c = null;
                PgWalletService.sleepQuietly(service.config().applierEveryMillis());
            }
        }
        PgWalletService.closeQuietly(c);
    }

    private List<Target> load(Connection c) throws SQLException {
        List<Target> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT account_id, partition_id FROM account WHERE aggregate AND kind<>8 AND partition_id = ANY(?) ORDER BY 1")) {
            ps.setArray(1, c.createArrayOf("int4", PgWalletService.box(service.ownedPartitions())));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Target(rs.getObject(1, UUID.class), rs.getInt(2)));
                }
            }
        }
        c.commit();
        return out;
    }

    private void applyOne(Connection c, Target t) throws SQLException {
        long started = service.clock().millis();
        long expected = service.epoch(t.partition());
        if (expected == 0) {
            return;
        }
        try {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT h.owner_epoch FROM " + service.ownershipRows() + " WHERE h.partition_id = ? FOR SHARE OF h")) {
                ps.setInt(1, t.partition());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next() || rs.getLong(1) != expected) {
                        c.rollback();
                        service.lost(t.partition(), expected);
                        return;
                    }
                    if (service.epoch(t.partition()) != expected) {
                        c.rollback();
                        return;
                    }
                }
            }
            long n;
            try (PreparedStatement ps = c.prepareStatement("SELECT applied FROM bzn_wallet_apply(?)")) {
                ps.setObject(1, t.account());
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    n = rs.getLong(1);
                }
            }
            c.commit();
            service.metrics().applierRuns.increment();
            service.metrics().entriesApplied.add(n);
            service.metrics().applierMicros.add((service.clock().millis() - started) * 1_000);
        } catch (SQLException e) {
            try {
                c.rollback();
            } catch (SQLException ignored) {
                // kết nối hỏng: vòng ngoài mở lại
            }
            throw e;
        }
    }
}
