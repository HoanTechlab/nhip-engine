package bzn.cluster.room;

import java.util.UUID;

public record SpinIntent(UUID transferId, UUID actionId, long userId, int currency, long amount,
                         InstantRules.Draw draw) {
}
