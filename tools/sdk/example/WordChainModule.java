package sample;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.StateRules;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Ví dụ theo lượt. Từ điển cố định cùng phiên bản gói, không cần vai, phiếu hay ví. */
public final class WordChainModule implements GameModule {
    @Override public String id() { return "word-chain"; }
    @Override public StateRules.Timed create(Context context) { return new Rules(); }

    private static final class Rules implements StateRules.Timed, StateRules.HostStart {
        private static final List<String> WORDS = List.of(
                "cây xanh", "xanh lá", "lá cây", "cây bút", "bút chì", "chì màu", "màu xanh", "trời mưa");

        @Override public int minimumPlayers() { return 2; }
        @Override public int version() { return 2; }
        @Override public boolean readsVersion(int previous) { return previous == 1 || previous == 2; }

        // Bit thấp là cờ hết giờ. Ván cũ có bit kế tiếp bằng 0, chỉ đọc bảy mục đầu tiên.
        private static int limit(byte[] state) { return (state[1] & 2) == 0 ? 7 : WORDS.size(); }

        // Số người, cờ hết hạn, mã người theo thứ tự ghế rồi đến chỉ số các từ đã dùng.
        @Override public byte[] initialState() { return new byte[2]; }

        @Override public byte[] begin(List<Long> players) {
            if (players.size() < 2 || players.size() > 4 || players.stream().anyMatch(id -> id <= 0)
                    || players.stream().distinct().count() != players.size()) {
                throw new IllegalArgumentException("Cần 2–4 người chơi khác nhau");
            }
            var state = ByteBuffer.allocate(2 + Long.BYTES * players.size());
            state.put((byte) players.size()).put((byte) 2);
            players.forEach(state::putLong);
            return state.array();
        }

        private static int start(byte[] state) { return 2 + state[0] * Long.BYTES; }

        private static boolean allowed(byte[] state, int word) {
            for (int i = start(state); i < state.length; i++) if (state[i] == word) return false;
            if (state.length == start(state)) return true;
            String last = WORDS.get(state[state.length - 1]);
            String syllable = last.substring(last.lastIndexOf(' ') + 1);
            return WORDS.get(word).startsWith(syllable + " ");
        }

        @Override public Turn turn(byte[] state) {
            if (finished(state)) throw new IllegalArgumentException("Ván chưa mở hoặc đã kết thúc");
            int count = state.length - start(state);
            int offset = 2 + (count % state[0]) * Long.BYTES;
            return new Turn(count + 1, ByteBuffer.wrap(state).getLong(offset), 30_000);
        }

        @Override public Transition apply(byte[] state, long user, int command, byte[] payload) {
            if (command != 1 || payload.length > 80 || user != turn(state).player()) {
                throw new IllegalArgumentException("Sai lượt hoặc lệnh");
            }
            var text = new String(payload, StandardCharsets.UTF_8).strip().toLowerCase(Locale.ROOT);
            int word = WORDS.indexOf(Normalizer.normalize(text, Normalizer.Form.NFC));
            if (word < 0 || word >= limit(state) || !allowed(state, word)) throw new IllegalArgumentException("Từ không hợp lệ");
            byte[] next = Arrays.copyOf(state, state.length + 1);
            next[state.length] = (byte) word;
            return new Transition(next, WORDS.get(word).getBytes(StandardCharsets.UTF_8));
        }

        @Override public boolean finished(byte[] state) {
            if (state[0] == 0 || (state[1] & 1) != 0) return true;
            for (int word = 0; word < limit(state); word++) if (allowed(state, word)) return false;
            return true;
        }

        @Override public byte[] timeout(byte[] state) {
            var next = state.clone();
            next[1] |= 1;
            return next;
        }

        @Override public byte[] view(byte[] state) {
            var words = new java.util.StringJoiner("\n");
            for (int i = start(state); i < state.length; i++) words.add(WORDS.get(state[i]));
            return words.toString().getBytes(StandardCharsets.UTF_8);
        }
    }
}
