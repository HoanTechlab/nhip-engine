package bzn.wallet.pg;

import bzn.wallet.api.WalletRequest;

/** Lỗi cài để test (T-S3-1): lệnh đã commit nhưng phản hồi bị mất. */
@FunctionalInterface
interface Fault {
    boolean loseReply(WalletRequest request);
}
