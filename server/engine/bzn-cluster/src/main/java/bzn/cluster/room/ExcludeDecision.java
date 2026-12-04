package bzn.cluster.room;

import java.util.UUID;

/** Quyết định loại một vé chưa giữ được tiền khi khoá cược; ví thực hiện bằng {@code cancel(transferId)}. */
public record ExcludeDecision(UUID transferId) {
}
