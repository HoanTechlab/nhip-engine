package bzn.cluster.room;

import java.util.UUID;

public record SpinIntent(UUID transferId, UUID actionId, long userId, int currency, long amount,
                         InstantRules.Draw draw, int rulesVersion) {
    public SpinIntent(UUID transferId, UUID actionId, long userId, int currency, long amount, InstantRules.Draw draw) {
        this(transferId, actionId, userId, currency, amount, draw, 1);
    }

    public SpinIntent {
        if (rulesVersion <= 0) {
            throw new IllegalArgumentException("Phiên bản luật không hợp lệ");
        }
    }
}
