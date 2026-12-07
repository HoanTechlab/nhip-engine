package bzn.cluster.room;

/** Quyết định chốt một vé. Payout là tổng tiền trả, gồm cả phần hoàn cược nếu vé hoà. */
public record SettlementDecision(BetIntent bet, long payout, boolean expired) {
}
