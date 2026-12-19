package bzn.cell;

import static bzn.cell.HostedRooms.query;

import bzn.gateway.bus.Subjects;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.RoomMembership;
import bzn.protocol.client.v1alpha1.SystemOp;
import io.nats.client.Connection;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

/** Quét theo hạn, không tạo bộ đếm giờ riêng cho từng tài khoản. Các nút chia nhau phát thông báo. */
final class RoomMaintenance implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(RoomMaintenance.class.getName());
    private final DataSource db;
    private final Connection bus;
    private final java.util.concurrent.ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("room-members").factory());

    RoomMaintenance(DataSource db, Connection bus) {
        this.db = db;
        this.bus = bus;
        worker.scheduleWithFixedDelay(this::run, 250, 500, TimeUnit.MILLISECONDS);
    }

    private int untilCleanup = 120;

    private void run() {
        try {
            expire();
            publish();
            if (--untilCleanup <= 0) {
                untilCleanup = 120;
                try (var c = db.getConnection(); var q = c.createStatement();
                        var r = q.executeQuery("SELECT bzn_prune_playback()")) {
                    if (r.next() && r.getBoolean(1)) untilCleanup = 1;
                    if (HostedEntry.prune(c)) untilCleanup = 1;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            if (!worker.isShutdown()) LOG.log(System.Logger.Level.WARNING, "Sẽ quét lại thành viên phòng", e);
        }
    }

    private void expire() throws SQLException {
        try (var c = db.getConnection()) {
            var rooms = new ArrayList<Long>();
            try (var q = query(c, """
                    SELECT room_id FROM (
                       SELECT room_id,idle_until AS due FROM hosted_member
                       WHERE role IN ('PLAYER','OBSERVER') AND idle_until<=statement_timestamp()
                       UNION ALL SELECT room_id,abandon_at FROM hosted_room WHERE abandon_at<=statement_timestamp()
                       UNION ALL SELECT room_id,start_deadline FROM hosted_room WHERE start_deadline<=statement_timestamp()
                       UNION ALL SELECT room_id,deadline FROM hosted_vote
                       WHERE status='OPEN' AND deadline<=statement_timestamp()
                    ) pending GROUP BY room_id ORDER BY min(due) LIMIT 128
                    """); var r = q.executeQuery()) {
                while (r.next()) rooms.add(r.getLong(1));
            }
            if (rooms.isEmpty()) return;
            c.setAutoCommit(false);
            try (var q = query(c, "SELECT bzn_hosted_expire(?)"); var deadline = c.createStatement()) {
                for (long room : rooms) {
                    if (worker.isShutdown()) return;
                    try {
                        deadline.execute("SET LOCAL lock_timeout='100ms'");
                        q.setLong(1, room);
                        q.execute();
                        c.commit();
                    } catch (SQLException e) {
                        c.rollback();
                        if (!"55P03".equals(e.getSQLState())) LOG.log(System.Logger.Level.WARNING, "Lỗi hết hạn phòng", e);
                    }
                }
            }
        }
    }

    private void publish() throws Exception {
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            boolean changed = false;
            try (var q = query(c, """
                    UPDATE hosted_removal SET sent=true WHERE id IN (
                      SELECT id FROM hosted_removal WHERE NOT sent ORDER BY id LIMIT 512 FOR UPDATE SKIP LOCKED)
                    RETURNING room_id,user_id,membership_id,reason
                    """); var r = q.executeQuery()) {
                while (r.next()) {
                    var body = RoomMembership.newBuilder().setMembershipId(r.getString(3)).setReason(r.getString(4));
                    bus.publish(Subjects.userOut(r.getLong(2)), Envelope.newBuilder()
                            .setRoom(r.getLong(1)).setOp(SystemOp.SYSTEM_OP_ROOM_REMOVED_VALUE)
                            .setBody(body.build().toByteString()).build().toByteArray());
                    changed = true;
                }
            }
            var directories = new HashSet<String>();
            try (var q = query(c, """
                    WITH pending AS MATERIALIZED (
                      SELECT h.room_id,h.directory_dirty,m.module_id
                      FROM hosted_room h JOIN room_module m USING(room_id)
                      WHERE h.published<>h.revision ORDER BY h.room_id LIMIT 512 FOR UPDATE OF h SKIP LOCKED
                    )
                    UPDATE hosted_room h SET published=h.revision,directory_dirty=false FROM pending p
                    WHERE h.room_id=p.room_id RETURNING h.room_id,p.module_id,p.directory_dirty
                    """); var r = q.executeQuery()) {
                while (r.next()) {
                    long room = r.getLong(1);
                    if (r.getBoolean(3)) directories.add(r.getString(2));
                    bus.publish(Subjects.roomOut(room), Envelope.newBuilder().setRoom(room)
                            .setOp(SystemOp.SYSTEM_OP_ROOM_CHANGED_VALUE).build().toByteArray());
                    changed = true;
                }
            }
            for (String module : directories) {
                bus.publish(Subjects.DIRECTORY, module.getBytes(StandardCharsets.US_ASCII));
            }
            if (changed) bus.flush(Duration.ofMillis(500));
            c.commit();
        }
    }

    @Override public void close() {
        worker.shutdownNow();
    }
}
