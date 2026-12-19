package bzn.gateway.dev;

import bzn.cell.HostedRooms;
import bzn.cluster.room.GameModule;
import bzn.cluster.room.StateRules;
import bzn.journal.JdbcJournalStore;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import javax.sql.DataSource;

/** Chỉ dùng trong kiểm thử. Hai bộ đếm xác định để phát hiện mất mẫu, nhân đôi và lộ trạng thái kín. */
final class ClockFixture {
    private ClockFixture() {}

    static List<Long> create(DataSource db, JdbcJournalStore journal, Map<Long, HostedRooms.Binding> bindings)
            throws Exception {
        int count = Integer.getInteger("bzn.test.clockRooms", 0);
        if (count < 0 || count > 65) throw new IllegalArgumentException("Số phòng thử sai");
        int spies = Integer.getInteger("bzn.test.spyRooms", 0);
        if (spies < 0 || spies > 32) throw new IllegalArgumentException("Số phòng Gián điệp sai");
        String sample = System.getProperty("bzn.test.sampleModule", "");
        int capacity = Integer.getInteger("bzn.test.sampleCapacity", 4);
        if (capacity < 2 || capacity > 12) throw new IllegalArgumentException("Số ghế sai");
        int total = count + spies + (sample.isEmpty() ? 0 : 2);
        if (total == 0) return List.of();
        GameModule extra = sample.isEmpty() ? null : ServiceLoader.load(GameModule.class).stream()
                .map(ServiceLoader.Provider::get).filter(mod -> mod.id().equals(sample)).findFirst().orElseThrow();
        GameModule spy = spies == 0 ? null : ServiceLoader.load(GameModule.class).stream()
                .map(ServiceLoader.Provider::get).filter(mod -> mod.id().equals("spy")).findFirst().orElseThrow();
        var random = new java.security.SecureRandom();
        var ids = new ArrayList<Long>();
        try (var c = db.getConnection();
                var module = c.prepareStatement("""
                        INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms)
                        VALUES(?,?,?,'state',0,0)
                        """);
                var seats = c.prepareStatement("INSERT INTO room_seating(room_id,capacity,hold_ms) VALUES(?,?,15000)");
                var enable = c.prepareStatement("SELECT bzn_enable_hosted(?,300)")) {
            for (int index = 0; index < total; index++) {
                boolean external = index >= count + spies;
                GameModule game = external ? extra : index >= count ? spy : null;
                long id = external ? 6200 + index - count - spies : game != null ? 6100 + index - count : 5000 + index;
                journal.createRoom(id);
                var name = game != null ? game.id() : id == 5000 ? "test-timed" : "test-live";
                StateRules rules = game != null ? (StateRules) game.create(new GameModule.Context(id, random::nextInt, 0))
                        : id == 5000 ? new TimedCounter() : new LiveCounter();
                bindings.put(id, new HostedRooms.Binding(name, null, rules));
                module.setLong(1, id);
                module.setString(2, name);
                module.setInt(3, rules.version());
                module.executeUpdate();
                seats.setLong(1, id);
                seats.setInt(2, external ? capacity : game != null ? 12 : 2);
                seats.executeUpdate();
                enable.setLong(1, id);
                enable.execute();
                ids.add(id);
            }
        }
        return ids;
    }

    private static final class TimedCounter implements StateRules.Timed, StateRules.Scored, StateRules.Voice {
        // Trong trận chỉ người có lượt riêng đầu tiên được vào thoại.
        @Override public List<Long> speakers(byte[] state) {
            return state[8] == 1 ? List.of(ByteBuffer.wrap(state).getLong()) : List.of();
        }
        @Override public byte[] initialState() { return new byte[10]; }
        @Override public byte[] begin(List<Long> players) {
            return ByteBuffer.wrap(initialState()).putLong(players.getFirst()).put((byte) 1).array();
        }
        @Override public Turn turn(byte[] state) {
            return new Turn(state[8], state[8] == 1 ? ByteBuffer.wrap(state).getLong() : 0, 1800);
        }
        @Override public byte[] timeout(byte[] state) {
            state[8]++;
            return state;
        }
        @Override public Transition apply(byte[] state, long user, int command, byte[] payload) {
            if (command != 1) throw new IllegalArgumentException();
            if (state[8] == 1) state[8]++;
            else state[9]++;
            return new Transition(state, new byte[] {state[9]});
        }
        @Override public byte[] view(byte[] state) { return new byte[] {state[8], state[9]}; }
        @Override public boolean finished(byte[] state) { return state[8] > 2; }
        @Override public Map<Long, Integer> scores(byte[] state, List<Long> players) {
            return Map.of(players.getFirst(), (int) state[9], players.getLast(), (int) state[9]);
        }
    }

    private static final class LiveCounter implements StateRules.Realtime {
        @Override public byte[] initialState() { return new byte[9]; }
        @Override public int ticksPerSecond() { return 60; }
        @Override public boolean acceptsInput(byte[] payload) { return payload.length == 1 && payload[0] > 0; }
        @Override public byte[] step(byte[] state, long tick, List<Input> inputs) {
            var buf = ByteBuffer.wrap(state);
            long count = buf.getLong(0);
            for (var input : inputs) {
                if (input.payload()[0] == 127) state[8] = 1;
                else count += input.payload()[0];
            }
            return buf.putLong(0, count).array();
        }
        @Override public byte[] view(byte[] state) { return java.util.Arrays.copyOf(state, 8); }
        @Override public boolean finished(byte[] state) { return state[8] == 1; }
    }
}
