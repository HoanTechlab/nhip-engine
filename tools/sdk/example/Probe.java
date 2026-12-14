import bzn.cluster.room.GameModule;
import bzn.cluster.room.StateRules;
import java.util.ServiceLoader;

public final class Probe {
    public static void main(String[] args) {
        var module = ServiceLoader.load(GameModule.class).findFirst().orElseThrow();
        var rules = (StateRules) module.create(new GameModule.Context(11, bound -> 0, 0));
        var start = rules.initialState();
        var next = rules.apply(start, 7, 1, new byte[] {2});
        if (!"signals".equals(module.id()) || rules.version() != 1 || start[0] != 0
                || rules.view(next.state())[0] != 4 || next.reply()[0] != 4) {
            throw new IllegalStateException("Sai trạng thái hoặc phản hồi");
        }
    }
}
