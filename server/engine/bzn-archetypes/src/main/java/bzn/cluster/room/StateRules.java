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

    /** Luật có trận không tiền. Chỉ engine cấp danh sách người chơi và chốt kết quả. */
    interface Match extends StateRules {
        default byte[] begin(java.util.List<Long> players) { return initialState(); }
        boolean finished(byte[] state);
    }

    /** Điểm công khai do bộ luật tính khi kết thúc tự nhiên. Mỗi người chơi phải có đúng một điểm. */
    interface Scored extends Match {
        java.util.Map<Long, Integer> scores(byte[] state, java.util.List<Long> players);
    }

    /**
     * Với trò có phe riêng, trả về đúng một số đội (1..teamCount) cho mỗi người trong danh sách đầu trận.
     * Chỉ gọi nếu phòng đã bật chat đội. Engine chốt đội hình trong giao dịch mở trận.
     */
    interface TeamRoster extends Match {
        java.util.Map<Long, Integer> teams(byte[] initial, java.util.List<Long> players, int teamCount);
    }

    /** Trạng thái bền tiếp theo và phản hồi riêng cho người gửi. */
    record Transition(byte[] state, byte[] reply) {
    }
}
