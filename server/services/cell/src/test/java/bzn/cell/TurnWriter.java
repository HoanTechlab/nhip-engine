package bzn.cell;

import bzn.cluster.room.GameModule;
import bzn.core.time.Clock;
import bzn.games.spy.SpyModule;
import bzn.protocol.client.v1alpha1.RoomControl;
import io.nats.client.Nats;
import java.io.DataInputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.postgresql.ds.PGSimpleDataSource;

/** JVM con của bộ thử. Đứng yên ở biên giao dịch cho tới khi tiến trình cha dừng hẳn JVM này. */
final class TurnWriter {
    private TurnWriter() {}

    static HostedRooms.Binding spy(long room, boolean opening) {
        var rules = new SpyModule().create(new GameModule.Context(room, bound -> {
            if (!opening) throw new AssertionError("Bốc lại vai hoặc từ sau khi mở ván");
            return 0;
        }, 0));
        return new HostedRooms.Binding("spy", null, rules);
    }

    private static final class Barrier extends PGSimpleDataSource {
        private final transient Thread caller = Thread.currentThread();
        private final boolean timeout;
        private final boolean after;

        Barrier(boolean timeout, boolean after) {
            this.timeout = timeout;
            this.after = after;
        }

        @Override public Connection getConnection() throws SQLException {
            var db = super.getConnection();
            // Không chắn giao dịch phát thông báo của RoomMaintenance khi kiểm lệnh người chơi.
            if (!timeout && Thread.currentThread() != caller) return db;
            return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("commit")) {
                            if (after) db.commit();
                            System.out.println("TURN_BARRIER");
                            System.out.flush();
                            new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                            throw new AssertionError("Tiến trình thử chưa bị dừng");
                        }
                        try {
                            return method.invoke(db, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }
    }

    public static void main(String[] args) throws Exception {
        // Truyền thông tin phiên thử bằng ống riêng, không qua tham số tiến trình.
        var in = new DataInputStream(System.in);
        boolean timeout = in.readBoolean();
        var ds = new Barrier(timeout, in.readBoolean());
        ds.setUrl(in.readUTF());
        ds.setUser(in.readUTF());
        ds.setPassword(in.readUTF());
        var bus = Nats.connect(in.readUTF());
        try {
            long room = in.readLong();
            long player = in.readLong();
            String member = in.readUTF();
            var move = RoomControl.parseDelimitedFrom(in);
            var bindings = Map.of(room, spy(room, false));
            try (var db = ds.getConnection()) {
                if (!db.isValid(2)) throw new SQLException("Không kết nối được cơ sở dữ liệu thử");
            }
            System.out.println("TURN_READY");
            System.out.flush();
            if (in.read() != 1) return;
            if (timeout) {
                try (var loop = new MatchLoop(ds, bus, bindings, "n1", () -> true, Clock.system())) {
                    if (loop.realtime(room)) throw new AssertionError("Sai loại phòng");
                    new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                }
            } else {
                try (var rooms = new HostedRooms(ds, bus, bindings, false)) {
                    RoomControlFixture.send(rooms, player, room, member, move);
                }
            }
            throw new AssertionError("Không dừng được tại biên giao dịch");
        } finally {
            bus.close();
        }
    }
}
