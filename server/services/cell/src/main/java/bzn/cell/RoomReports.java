package bzn.cell;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

/** Một lô cho mỗi phòng mỗi lượt. Cùng con trỏ bền giữa các bản sao, tách khỏi hộp thư chơi. */
final class RoomReports implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(RoomReports.class.getName());
    private final DataSource db;
    private final java.util.concurrent.ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("room-history").factory());

    RoomReports(DataSource db) {
        this.db = db;
    }

    void start() {
        worker.scheduleWithFixedDelay(() -> {
            try {
                project();
            } catch (SQLException | RuntimeException failure) {
                LOG.log(System.Logger.Level.WARNING, "Không cập nhật được báo cáo phòng", failure);
            }
        }, 0, 500, TimeUnit.MILLISECONDS);
    }

    void project() throws SQLException {
        try (var c = db.getConnection(); var list = c.createStatement();
             var postpone = c.prepareStatement("""
                     UPDATE room_report_cursor SET retry_at=clock_timestamp()+interval '10 seconds'
                      WHERE room_id=?
                     """);
             var page = c.prepareStatement("SELECT bzn_room_history_step(?,NULL,512)")) {
            list.setQueryTimeout(3);
            page.setQueryTimeout(3);
            postpone.setQueryTimeout(3);
            var rooms = new ArrayList<Long>();
            try (var rows = list.executeQuery("""
                    SELECT r.room_id FROM room_report_cursor r JOIN room_head h USING(room_id)
                    WHERE h.last_seq>r.last_seq AND (r.retry_at IS NULL OR r.retry_at<=statement_timestamp())
                    ORDER BY r.advanced_at NULLS FIRST,r.room_id LIMIT 64
                    """)) {
                while (rows.next()) rooms.add(rows.getLong(1));
            }
            for (long room : rooms) {
                if (worker.isShutdown()) break;
                page.setLong(1, room);
                try {
                    page.execute();
                } catch (SQLException failure) {
                    LOG.log(System.Logger.Level.WARNING, "Không cập nhật lịch sử phòng " + room, failure);
                    postpone.setLong(1, room);
                    postpone.executeUpdate();
                }
            }
        }
    }

    @Override
    public void close() {
        worker.shutdownNow();
    }
}
