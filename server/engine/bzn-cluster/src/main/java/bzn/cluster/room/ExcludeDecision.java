package bzn.cluster.room;

import java.util.UUID;

/** Quyết định loại vé khi khoá cược; userId dùng để định tuyến lệnh huỷ tới đúng phân vùng của ví. */
public record ExcludeDecision(UUID transferId, long userId) {
}
