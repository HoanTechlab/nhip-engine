package bzn.cluster.room;

import java.util.UUID;

public record SpinIntent(UUID transferId, UUID actionId, long userId, int currency, long amount,
                         InstantRules.Draw draw, int rulesVersion, String parametersHash) {
    public SpinIntent(UUID transferId, UUID actionId, long userId, int currency, long amount, InstantRules.Draw draw,
                      int rulesVersion) {
        this(transferId, actionId, userId, currency, amount, draw, rulesVersion, "");
    }

    public SpinIntent(UUID transferId, UUID actionId, long userId, int currency, long amount, InstantRules.Draw draw) {
        this(transferId, actionId, userId, currency, amount, draw, 1);
    }

    public SpinIntent {
        if (!parametersHash.isEmpty() && !parametersHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Mã băm tham số không hợp lệ");
        }
        if (rulesVersion <= 0) {
            throw new IllegalArgumentException("Phiên bản luật không hợp lệ");
        }
    }
}
