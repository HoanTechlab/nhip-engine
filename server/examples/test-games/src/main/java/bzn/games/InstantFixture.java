package bzn.games;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.InstantRules;

public final class InstantFixture implements GameModule {
    @Override
    public String id() {
        return "mini-poker";
    }

    @Override
    public InstantRules create(Context context) {
        return new MiniPoker(context.random());
    }
}
