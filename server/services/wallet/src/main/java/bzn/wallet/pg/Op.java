package bzn.wallet.pg;

import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import java.util.concurrent.CompletableFuture;

/** Một lệnh đang chờ trong làn của chủ phân vùng. */
record Op(WalletRequest request, int partition, long epoch, byte[] hash, CompletableFuture<WalletResult> future,
          WalletStages.Sample sample) {
}
