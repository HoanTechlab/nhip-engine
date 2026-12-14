import bzn.cluster.room.GameModule;
import bzn.cluster.room.StateRules;
import bzn.cluster.room.TableRules;
import java.util.ServiceLoader;

public final class Probe {
    public static void main(String[] args) {
        var providers = ServiceLoader.load(GameModule.class);
        var module = providers.stream().map(ServiceLoader.Provider::get)
                .filter(p -> "signals".equals(p.id())).findFirst().orElseThrow();
        var high = providers.stream().map(ServiceLoader.Provider::get)
                .filter(p -> "high-choice".equals(p.id())).findFirst().orElseThrow();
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
}
