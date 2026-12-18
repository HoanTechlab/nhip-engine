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

    /** Chỉ trò chơi chủ động bật thoại mới cho phép trao đổi tín hiệu giữa các ghế. */
    interface Voice extends Match {
        java.util.List<Long> speakers(byte[] state);
    }

    /** Bật thông báo vào, rời phòng và lời mở ván công khai trong lịch sử trò chuyện. */
    interface Notices extends Match {
        String openingNotice(byte[] publicState);
    }

    /** Phòng chơi vui có chủ tự sẵn sàng và hạn chuyển quyền khi đủ ghế. */
    interface HostStart extends Match {
        int minimumPlayers();
    }

    /** Lượt bắt đầu từ 1. player=0 cho phép mỗi người gửi một lệnh trong cùng lượt. */
    record Turn(long number, long player, int millis) {
        public Turn {
            if (number < 1 || player < 0 || millis < 100 || millis > 86_400_000) {
                throw new IllegalArgumentException("Lượt không hợp lệ");
            }
        }
    }

    /** Hạn do máy chủ đặt khi vào lượt. Hết hạn phải kết thúc hoặc sang lượt kế. */
    interface Timed extends Match {
        Turn turn(byte[] state);
        byte[] timeout(byte[] state);

        /** Chỉ áp dụng cho lượt chung. Gửi lại cần thấy phiên bản của lệnh trước của chính mình. */
        default boolean revisable(byte[] state) { return false; }
    }

    /** Một mẫu điều khiển thay thế mẫu trước của cùng người chơi. */
    record Input(long player, long sequence, byte[] payload) {}

    /** Mô phỏng bước cố định, trong mỗi bước có thể không có đầu vào. */
    interface Realtime extends Match {
        int ticksPerSecond();
        boolean acceptsInput(byte[] payload);
        byte[] step(byte[] state, long tick, java.util.List<Input> inputs);

        @Override
        default Transition apply(byte[] state, long userId, int command, byte[] payload) {
            throw new IllegalArgumentException("Dùng kênh điều khiển theo nhịp");
        }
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
