package bzn.cluster.room;

import java.util.UUID;

/**
 * Ý định cược trong một ván: mã chuyển khoản do server sinh lúc ghi journal, dùng lại cho mọi lần thử lại với ví.
 */
public record BetIntent(UUID transferId, UUID actionId, long round, long userId, int currency, long amount,
                        int selection, long betClosesAt) {

    public BetIntent(UUID transferId, UUID actionId, long round, long userId, int currency, long amount) {
        this(transferId, actionId, round, userId, currency, amount, 0, 0);
    }
}
