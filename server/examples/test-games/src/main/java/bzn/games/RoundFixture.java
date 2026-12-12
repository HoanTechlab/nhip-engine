package bzn.games;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.RoundRules;

public final class RoundFixture implements GameModule {
    @Override
    public String id() {
        return "bau-cua";
    }

    @Override
    public RoundRules create(Context context) {
        return new BauCua(context.bettingMillis(), context.random());
    }
}
