package bzn.games.spy;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import bzn.protocol.spy.v1.Board;
import bzn.protocol.spy.v1.Phase;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/** Đối chứng luật 5. Dữ liệu thử cố định, không đọc vai hoặc từ của người dùng thật. */
final class SpyReferenceTest {
    private static SpyRules rules() {
        return new SpyRules(List.of(List.of("Bút chì", "Bút bi")), bound -> bound - 1);
    }

    private static void append(MessageDigest out, byte[] bytes) {
        out.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
        out.update(bytes);
    }

    private static String trace(int count) throws Exception {
        var players = LongStream.range(21, 21 + count).boxed().toList();
        var rules = rules();
        byte[] state = rules.begin(players);
        var out = MessageDigest.getInstance("SHA-256");
        for (int steps = 0; steps < 120; steps++) {
            // Nạp lại luật sau từng bước như khi đổi chủ ghi.
            rules = rules();
            byte[] shared = rules.view(state);
            var board = Board.parseFrom(shared);
            assertThat(rules.forPlayer(state, 900)).isEmpty();
            append(out, shared);
            append(out, rules.speakers(state).toString().getBytes(UTF_8));
            for (long id : players) append(out, rules.forPlayer(state, id));
            if (rules.finished(state)) {
                assertThat(board.hasReveal()).isTrue();
                append(out, new TreeMap<>(rules.scores(state, players)).toString().getBytes(UTF_8));
                return HexFormat.of().formatHex(out.digest());
            }
            assertThat(board.hasReveal()).isFalse();
            var turn = rules.turn(state);
            append(out, (turn.number() + "/" + turn.player() + "/" + turn.millis()).getBytes(UTF_8));
            var active = board.getActiveList();
            state = switch (board.getPhase()) {
                case PHASE_CLUE -> rules.apply(state, turn.player(), 1,
                        ("Gợi ý số " + turn.number()).getBytes(UTF_8)).state();
                case PHASE_DISCUSSION -> rules.apply(state, active.get(board.getReadyToVoteCount()), 4, new byte[0]).state();
                case PHASE_VOTE -> {
                    // Mỗi người chọn người kế bên để buộc bầu phụ ở vòng đầu.
                    int i = board.getSubmitted();
                    if (board.getRound() > 1 || i == active.size()) yield rules.timeout(state);
                    yield rules.apply(state, active.get(i), 2,
                            active.get((i + 1) % active.size()).toString().getBytes(UTF_8)).state();
                }
                case PHASE_RUNOFF -> {
                    if (board.getSubmitted() > 0) yield rules.timeout(state);
                    // Ưu tiên loại Mr. White nếu có, nếu không thì loại gián điệp.
                    long target = players.getLast() - (count >= 10 ? 3 : count >= 7 ? 2 : count >= 6 ? 1 : 0);
                    yield rules.apply(state, players.getFirst(), 2, Long.toString(target).getBytes(UTF_8)).state();
                }
                case PHASE_GUESS -> rules.apply(state, turn.player(), 6, "Bút bi".getBytes(UTF_8)).state();
                default -> throw new AssertionError("Giai đoạn chưa biết");
            };
        }
        throw new AssertionError("Không kết thúc được ván");
    }

    @Test
    void matchesV5AcrossRosterBoundaries() throws Exception {
        // Ghi một lần trước khi tách. Dấu kiểm gồm góc nhìn công khai, cá nhân, lượt, hạn và điểm.
        assertThat(trace(3)).isEqualTo("6c8661fb239a2ae76630748f1546500d4cbe2149aac1c687cc1c8fcf8bf84b32");
        assertThat(trace(5)).isEqualTo("045ae56eae07a9a45730db4ef76a0742754dfd306925793e57e3e4b56c7605d5");
        assertThat(trace(6)).isEqualTo("9c7dcb5a4fe56bbd006926cda6f074088a915e6306b6e84fd018698435f0aac5");
        assertThat(trace(7)).isEqualTo("d44b28fd6368f6acfdaaf87a2f59a48bb86dbc8a310d4f8c971fdecb137cba33");
        assertThat(trace(9)).isEqualTo("b8463f5de20921761bd48b6de0a1fc7aff4000f1606122c9f2cda3d7994c30b2");
        assertThat(trace(10)).isEqualTo("4ef4f8feef17917bfab0189d947194421475d0e9b641a44bafeea8f6279a2f37");
        assertThat(trace(12)).isEqualTo("87307de338c2d43b52657032c022df589e335baef7334ce04a266a1a534be4ef");
    }

    @Test
    void publicPollHidesTargetButCannotHideNightActivity() throws Exception {
        var rules = rules();
        byte[] start = rules.begin(List.of(21L, 22L, 23L));
        while (Board.parseFrom(rules.view(start)).getPhase() != Phase.PHASE_VOTE) start = rules.timeout(start);
        byte[] first = rules.apply(start, 21, 2, "22".getBytes(UTF_8)).state();
        byte[] other = rules.apply(start, 21, 2, "23".getBytes(UTF_8)).state();
        assertThat(rules.view(first)).isEqualTo(rules.view(other));
        assertThat(rules.forPlayer(first, 21)).isNotEqualTo(rules.forPlayer(other, 21));
        for (long id : List.of(22L, 23L, 900L))
            assertThat(rules.forPlayer(first, id)).isEqualTo(rules.forPlayer(other, id));
        // Một lựa chọn và không lựa chọn phải bất khả phân biệt ở đêm kín. Luật 5 công bố số phiếu.
        assertThat(Board.parseFrom(rules.view(start)).getSubmitted()).isZero();
        assertThat(Board.parseFrom(rules.view(first)).getSubmitted()).isOne();
    }
}
