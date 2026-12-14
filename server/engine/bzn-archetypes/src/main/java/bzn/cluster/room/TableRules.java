package bzn.cluster.room;

/**
 * Luật thuần cho một ván hai ghế, mỗi người chọn riêng một mã từ 1 đến 3.
 * Chỉ gọi khi cả hai đã chọn. Hạn, mức tiền, phí và lệnh ví thuộc về dịch vụ bàn.
 * Không dùng thời gian, số ngẫu nhiên hoặc trạng thái ngoài hai đầu vào để chọn kết quả.
 */
@FunctionalInterface
public interface TableRules extends StateRules {
    enum Winner { FIRST, SECOND, DRAW }

    Winner winner(int firstChoice, int secondChoice);

    @Override
    default byte[] initialState() {
        return new byte[] {0};
    }

    @Override
    default Transition apply(byte[] state, long userId, int command, byte[] payload) {
        throw new IllegalArgumentException("Dùng luồng lệnh bàn");
    }

    @Override
    default byte[] view(byte[] state) {
        return new byte[] {0};
    }
}
