package bzn.cluster.room;

/**
 * Phòng có trạng thái riêng, không yêu cầu nghiệp vụ ví. Engine tuần tự hoá lệnh và chỉ công bố sau commit.
 * Luật chỉ tính toán trên đầu vào, không thực hiện I/O. Dùng IllegalArgumentException để từ chối lệnh.
 */
public non-sealed interface StateRules extends GameRules {
    byte[] initialState();

    Transition apply(byte[] state, long userId, int command, byte[] payload);

    /** Phần trạng thái mọi thành viên được phép đọc. */
    byte[] view(byte[] state);

    /** Luật có hình chiếu riêng phải triển khai PlayerView. Phần này không phát chung. */
    interface PlayerView extends StateRules {
        byte[] forPlayer(byte[] state, long authenticatedUser);
    }

    /** Trạng thái bền tiếp theo và phản hồi riêng cho người gửi. */
    record Transition(byte[] state, byte[] reply) {
    }
}
