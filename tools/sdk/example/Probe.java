import bzn.cluster.room.GameModule;
import bzn.cluster.room.StateRules;
import bzn.cluster.room.TableRules;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.ServiceLoader;

public final class Probe {
    public static void main(String[] args) {
        var providers = ServiceLoader.load(GameModule.class);
        var module = providers.stream().map(ServiceLoader.Provider::get)
                .filter(p -> "signals".equals(p.id())).findFirst().orElseThrow();
        var high = providers.stream().map(ServiceLoader.Provider::get)
                .filter(p -> "high-choice".equals(p.id())).findFirst().orElseThrow();
        var words = providers.stream().map(ServiceLoader.Provider::get)
                .filter(p -> "word-chain".equals(p.id())).findFirst().orElseThrow();
        verifyTurns(words, List.of(31L, 32L));
        verifyTurns(words, List.of(31L, 32L, 33L, 34L));
        var table = (TableRules) high.create(new GameModule.Context(13, bound -> 0, 0));
        if (table.winner(1, 3) != TableRules.Winner.SECOND || table.winner(3, 1) != TableRules.Winner.FIRST
                || table.winner(2, 2) != TableRules.Winner.DRAW) {
            throw new IllegalStateException("Sai kết quả luật bàn");
        }
        var rules = (StateRules) module.create(new GameModule.Context(11, bound -> 0, 0));
        var start = rules.initialState();
        var next = rules.apply(start, 7, 1, new byte[] {2});
        if (!"signals".equals(module.id()) || rules.version() != 1 || start[0] != 0
                || rules.view(next.state())[0] != 4 || next.reply()[0] != 4) {
            throw new IllegalStateException("Sai trạng thái hoặc phản hồi");
        }
    }

    private static void verifyTurns(GameModule module, List<Long> players) {
        var context = new GameModule.Context(14, bound -> 0, 0);
        var rules = (StateRules.Timed) module.create(context);
        var state = rules.begin(players);
        if (rules.version() != 2 || !rules.readsVersion(1) || rules.readsVersion(3)
                || !(rules instanceof StateRules.HostStart policy) || policy.minimumPlayers() != 2) {
            throw new IllegalStateException("Hồ sơ luật Nối Từ không đúng");
        }
        byte[] old = state.clone();
        old[1] = 0;
        reject(rules, old, players.getFirst(), "trời mưa");
        var fresh = rules.apply(state, players.getFirst(), 1, "trời mưa".getBytes(StandardCharsets.UTF_8));
        if (!rules.finished(fresh.state()) || rules.finished(old)) throw new IllegalStateException("Lẫn từ điển");

        var sequence = List.of("cây xanh", "xanh lá", "lá cây", "cây bút", "bút chì", "chì màu", "màu xanh");
        for (int i = 0; i < sequence.size(); i++) {
            var player = players.get(i % players.size());
            var turn = rules.turn(state);
            if (turn.number() != i + 1 || turn.player() != player || turn.millis() != 30_000
                    || !rules.finished(rules.timeout(state)) || rules.finished(state)) {
                throw new IllegalStateException("Sai thứ tự, hạn lượt hoặc thay đổi dữ liệu gốc");
            }
            reject(rules, state, 99L, sequence.get(i));
            reject(rules, state, player, "cay xanh");
            if (i == 1) reject(rules, state, player, "cây bút");
            if (i == 3) reject(rules, state, player, "cây xanh");
            var result = rules.apply(state, player, 1, sequence.get(i).getBytes(StandardCharsets.UTF_8));
            if (!rules.turn(state).equals(turn)) throw new IllegalStateException("Đã sửa ảnh cũ");
            state = result.state();
            // Khởi tạo lại ở mỗi bước như khi nạp bộ luật trên nút nhận phòng.
            rules = (StateRules.Timed) module.create(context);
            var visible = new String(rules.view(state), StandardCharsets.UTF_8);
            if (!visible.equals(String.join("\n", sequence.subList(0, i + 1)))) {
                throw new IllegalStateException("Ảnh công khai sai");
            }
        }
        if (!rules.finished(state)) throw new IllegalStateException("Chưa kết thúc khi hết từ");
    }

    private static void reject(StateRules.Timed rules, byte[] state, long user, String text) {
        try {
            rules.apply(state, user, 1, text.getBytes(StandardCharsets.UTF_8));
            throw new IllegalStateException("Đã nhận từ hoặc người sai");
        } catch (IllegalArgumentException expected) {
            // Đúng hợp đồng từ chối và không chuyển lượt.
        }
    }
}
