package bzn.journal;

import java.util.Arrays;
import java.util.Objects;

/** Ảnh chụp trạng thái phòng tại {@code seq}; phục hồi = nạp ảnh chụp rồi phát lại journal sau {@code seq}. */
public record Snapshot(long seq, long epoch, byte[] state) {

    public Snapshot {
        state = state.clone();
    }

    @Override
    public byte[] state() {
        return state.clone();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Snapshot s && seq == s.seq && epoch == s.epoch && Arrays.equals(state, s.state);
    }

    @Override
    public int hashCode() {
        return Objects.hash(seq, epoch, Arrays.hashCode(state));
    }

    /** Tất định (không in mã băm định danh của mảng): dấu vết DST phải giống nhau giữa các lần chạy. */
    @Override
    public String toString() {
        return "Snapshot[seq=" + seq + ", epoch=" + epoch + ", bytes=" + state.length + "]";
    }
}
