package bzn.games.spy;

import static bzn.protocol.spy.v1.Outcome.OUTCOME_CITIZENS;
import static bzn.protocol.spy.v1.Outcome.OUTCOME_DRAW;
import static bzn.protocol.spy.v1.Outcome.OUTCOME_MR_WHITE;
import static bzn.protocol.spy.v1.Outcome.OUTCOME_SPIES;
import static bzn.protocol.spy.v1.Phase.PHASE_CLUE;
import static bzn.protocol.spy.v1.Phase.PHASE_DISCUSSION;
import static bzn.protocol.spy.v1.Phase.PHASE_GUESS;
import static bzn.protocol.spy.v1.Phase.PHASE_RUNOFF;
import static bzn.protocol.spy.v1.Phase.PHASE_VOTE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import bzn.cluster.room.GameModule;
import bzn.protocol.spy.v1.Board;
import bzn.protocol.spy.v1.Hand;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.ServiceLoader;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class SpyRulesTest {
    private static final List<Long> PLAYERS = List.of(21L, 22L, 23L, 24L);
    private final SpyRules rules = new SpyRules(List.of(List.of("Cà phê", "Trà sữa")), n -> 0);
    private byte[] state = rules.begin(PLAYERS);

    private Board board() throws Exception { return Board.parseFrom(rules.view(state)); }
    private Hand hand(long id) throws Exception { return Hand.parseFrom(rules.forPlayer(state, id)); }
    private void act(long id, int command, String data) {
        state = rules.apply(state, id, command, data.getBytes(UTF_8)).state();
    }
    private void vote(long id, long target) { act(id, 2, Long.toString(target)); }
    private void ready(long id) { act(id, 4, ""); }
    private void describeAll() throws Exception {
        while (board().getPhase() == PHASE_CLUE) state = rules.timeout(state);
        assertThat(board().getPhase()).isEqualTo(PHASE_DISCUSSION);
    }
    private void discussUntilTimeout() throws Exception {
        describeAll();
        state = rules.timeout(state);
    }

    @Test
    void serviceAndRoster() {
        assertThat(ServiceLoader.load(GameModule.class)).extracting(GameModule::id).contains("spy");
        assertThatIllegalArgumentException().isThrownBy(() -> rules.begin(List.of(1L, 2L)));
        assertThatIllegalArgumentException().isThrownBy(() -> rules.begin(List.of(1L, 2L, 3L, 1L)));
        assertThatIllegalArgumentException().isThrownBy(() -> rules.begin(LongStream.range(1, 14).boxed().toList()));
        assertThatIllegalArgumentException().isThrownBy(() -> rules.scores(state, PLAYERS));
    }

    @Test
    void noSecretInPublicStateOrOtherPlayersHand() throws Exception {
        assertThat(board().hasReveal()).isFalse();
        assertThat(hand(21).getWord()).isEqualTo("Trà sữa");
        assertThat(hand(22).getWord()).isEqualTo("Cà phê");
        assertThat(rules.forPlayer(state, 900)).isEmpty();
        assertThat(new String(rules.view(state), UTF_8)).doesNotContain("Trà sữa", "Cà phê");
        discussUntilTimeout();
        var before = state;
        vote(21, 22);
        assertThat(hand(21).getVotedFor()).isEqualTo(22);
        assertThat(hand(22).getVotedFor()).isZero();
        assertThat(board().getSubmitted()).isOne();
        assertThat(board().getTalliesList()).isEmpty();
        assertThat(rules.view(state)).isEqualTo(rules.view(rules.apply(before, 21, 2, "23".getBytes(UTF_8)).state()));
        assertThatIllegalArgumentException().isThrownBy(() -> vote(21, 22));
        vote(21, 23);
        assertThat(hand(21).getVotedFor()).isEqualTo(23);
        assertThat(board().getSubmitted()).isOne();
        assertThatIllegalArgumentException().isThrownBy(() -> act(21, 5, "23"));
        act(21, 5, "");
        assertThat(board().getSubmitted()).isZero();
        assertThat(hand(21).getVotedFor()).isZero();
        assertThatIllegalArgumentException().isThrownBy(() -> act(21, 5, ""));
        assertThatIllegalArgumentException().isThrownBy(() -> vote(22, 22));
        assertThatIllegalArgumentException().isThrownBy(() -> vote(22, 25));
        assertThatIllegalArgumentException().isThrownBy(() -> vote(30, 21));
    }

    @Test
    void validatesCluesAndTurns() throws Exception {
        assertThat(rules.turn(state).millis()).isEqualTo(40_000);
        assertThatIllegalArgumentException().isThrownBy(() -> act(22, 1, "Ngọt"));
        assertThatIllegalArgumentException().isThrownBy(() -> vote(21, 22));
        for (var text : List.of(" ", "a".repeat(61), "TrÀ-SỮA", "Tra sua", "hai\ndòng", "a\u202Eb")) {
            assertThatIllegalArgumentException().isThrownBy(() -> act(21, 1, text));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> rules.apply(state, 21, 1, new byte[] {-1}));
        act(21, 1, " Ngọt quá ");
        assertThat(board().getClues(0).getText()).isEqualTo("Ngọt quá");
        assertThatIllegalArgumentException().isThrownBy(() -> act(22, 1, "ngot qua!"));
        act(22, 3, "");
        describeAll();
        assertThat(board().getCluesCount()).isEqualTo(4);
        assertThat(rules.turn(state).number()).isEqualTo(5);
        assertThat(rules.turn(state).millis()).isEqualTo(45_000);
        assertThat(rules.turn(state).player()).isZero();
        ready(21);
        state = rules.timeout(state);
        assertThat(board().getPhase()).isEqualTo(PHASE_VOTE);
        assertThat(board().getReadyToVoteList()).isEmpty();
        assertThat(board().getCandidatesList()).isEqualTo(PLAYERS);
        assertThat(rules.turn(state).number()).isEqualTo(6);
        assertThat(rules.turn(state).millis()).isEqualTo(25_000);
        vote(21, 22);
        vote(22, 21);
    }

    @Test
    void readyIsPublicButNeverCastsAVoteOrExtendsDiscussion() throws Exception {
        assertThatIllegalArgumentException().isThrownBy(() -> ready(21));
        for (long id : PLAYERS) act(id, 1, "Gợi ý " + id);
        var turn = rules.turn(state);
        assertThat(board().getPhase()).isEqualTo(PHASE_DISCUSSION);
        assertThat(board().getCandidatesList()).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> vote(21, 22));
        assertThatIllegalArgumentException().isThrownBy(() -> act(22, 4, "21"));
        assertThatIllegalArgumentException().isThrownBy(() -> act(22, 3, ""));
        assertThatIllegalArgumentException().isThrownBy(() -> ready(99));
        ready(23);
        assertThatIllegalArgumentException().isThrownBy(() -> ready(23));
        ready(21);
        ready(24);
        assertThat(board().getReadyToVoteList()).containsExactly(23L, 21L, 24L);
        assertThat(rules.turn(state)).isEqualTo(turn);
        assertThat(hand(21).getVotedFor()).isZero();
        assertThat(board().getSubmitted()).isZero();
        var onDeadline = rules.timeout(state);
        ready(22);
        assertThat(state).isEqualTo(onDeadline);
        assertThat(board().getPhase()).isEqualTo(PHASE_VOTE);
        assertThat(board().getReadyToVoteCount()).isZero();
        assertThatIllegalArgumentException().isThrownBy(() -> ready(22));
        assertThat(rules.version()).isEqualTo(6);
        assertThat(rules.minimumPlayers()).isEqualTo(3);
        assertThat(rules.readsVersion(1)).isTrue();
        assertThat(rules.readsVersion(2)).isTrue();
        assertThat(rules.readsVersion(3)).isTrue();
        assertThat(rules.readsVersion(4)).isTrue();
        assertThat(rules.readsVersion(5)).isTrue();
        assertThat(rules.readsVersion(6)).isTrue();
        assertThat(rules.readsVersion(7)).isFalse();
    }

    @Test
    void clueFilterComparesWholeWordsInVietnamese() {
        var pets = new SpyRules(List.of(List.of("Mèo", "Chó")), n -> 0);
        var initial = pets.begin(PLAYERS);
        assertThat(pets.apply(initial, 21, 1, "Thích chơi ngoài sân".getBytes(UTF_8)).state()).isNotEmpty();
        for (String text : List.of("Con chó", "C.H.Ó", "c h o", "Đây là CHO!")) {
            assertThatIllegalArgumentException().isThrownBy(() -> pets.apply(initial, 21, 1, text.getBytes(UTF_8)));
        }
    }

    @Test
    void runoffRestrictsCandidatesAndScoresOnlyAtFinish() throws Exception {
        assertThat(rules.revisable(state)).isFalse();
        discussUntilTimeout();
        var turn = rules.turn(state);
        assertThat(rules.revisable(state)).isTrue();
        vote(21, 22);
        vote(22, 21);
        vote(23, 21);
        vote(24, 21);
        assertThat(board().getSubmitted()).isEqualTo(4);
        assertThat(rules.turn(state)).isEqualTo(turn);
        assertThat(board().getTalliesCount()).isZero();
        vote(24, 22);
        state = rules.timeout(state);
        assertThat(board().getPhase()).isEqualTo(PHASE_RUNOFF);
        assertThat(rules.revisable(state)).isTrue();
        assertThat(board().getCandidatesList()).containsExactly(21L, 22L);
        assertThat(hand(21).getVotedFor()).isZero();
        assertThat(rules.turn(state).millis()).isEqualTo(15_000);
        assertThatIllegalArgumentException().isThrownBy(() -> vote(21, 23));
        vote(22, 21);
        state = rules.timeout(state);
        assertThat(board().getReveal().getOutcome()).isEqualTo(OUTCOME_CITIZENS);
        assertThat(board().getReveal().getSpiesList()).containsExactly(21L);
        assertThat(rules.scores(state, PLAYERS)).isEqualTo(Map.of(21L, 0, 22L, 1, 23L, 1, 24L, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> vote(24, 21));
        assertThatIllegalArgumentException().isThrownBy(() -> rules.timeout(state));
    }

    @Test
    void eliminatedMemberCannotActAndParityEndsMatch() throws Exception {
        discussUntilTimeout();
        vote(21, 22);
        state = rules.timeout(state);
        assertThat(rules.turn(state).player()).isEqualTo(23);
        assertThatIllegalArgumentException().isThrownBy(() -> act(22, 1, "Thử xem"));
        describeAll();
        assertThat(board().getReadyToVoteList()).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> ready(22));
        ready(21);
        ready(23);
        ready(24);
        assertThat(board().getPhase()).isEqualTo(PHASE_VOTE);
        assertThatIllegalArgumentException().isThrownBy(() -> vote(22, 21));
        assertThatIllegalArgumentException().isThrownBy(() -> vote(21, 22));
        vote(21, 23);
        vote(23, 24);
        vote(24, 23);
        state = rules.timeout(state);
        assertThat(board().getReveal().getOutcome()).isEqualTo(OUTCOME_SPIES);
        assertThat(rules.scores(state, PLAYERS)).isEqualTo(Map.of(21L, 1, 22L, 0, 23L, 0, 24L, 0));
    }

    @Test
    void tieThenSilenceCannotHang() throws Exception {
        discussUntilTimeout();
        for (int i = 0; i < 2; i++) {
            vote(21, 22);
            vote(22, 21);
            state = rules.timeout(state);
        }
        assertThat(board().getRound()).isEqualTo(2);
        discussUntilTimeout();
        state = rules.timeout(state);
        assertThat(board().getReveal().getOutcome()).isEqualTo(OUTCOME_DRAW);
        assertThat(rules.scores(state, PLAYERS).values()).containsOnly(0);
    }

    @Test
    void fullTableFitsSixRoundsOfLongCluesAndUnanimousTies() throws Exception {
        var roster = LongStream.range(0, 12).map(i -> Long.MAX_VALUE - i).boxed().toList();
        state = rules.begin(roster);
        assertThatIllegalArgumentException().isThrownBy(() -> act(roster.getFirst(), 1, "𠀀".repeat(60)));
        int serial = 0;
        for (int round = 1; round <= 6; round++) {
            var active = board().getActiveList();
            for (long id : active) act(id, 1, "ế".repeat(59) + (char) (0x4e00 + serial++));
            for (long id : active) ready(id);
            for (int i = 0; i < active.size(); i++) vote(active.get(i), active.get((i + 1) % active.size()));
            state = rules.timeout(state);
            assertThat(board().getPhase()).isEqualTo(PHASE_RUNOFF);
            if (round % 2 == 1) {
                for (int i = 0; i < active.size(); i++) vote(active.get(i), active.get((i + 1) % active.size()));
            } else {
                long target = roster.get(12 - round / 2);
                for (long id : active) vote(id, id == target ? roster.getFirst() : target);
            }
            state = rules.timeout(state);
            assertThat(state.length).isLessThan(32768);
            assertThat(rules.view(state).length).isLessThan(16384);
        }
        assertThat(board().getCluesCount()).isEqualTo(66);
        assertThat(board().getTalliesCount()).isEqualTo(12);
        assertThat(board().getReveal().getOutcome()).isEqualTo(OUTCOME_DRAW);
    }

    @Test
    void restartsFromBytesWithoutRedrawingAndStaysWithinEngineLimits() throws Exception {
        var random = new Random(19);
        for (int size = 3; size <= 12; size++) {
            var roster = LongStream.range(1, size + 1).map(x -> Long.MAX_VALUE - x).boxed().toList();
            for (int trial = 0; trial < 40; trial++) {
                state = new SpyModule().create(new GameModule.Context(1, random::nextInt, 0)).begin(roster);
                int actions = 0;
                while (!rules.finished(state)) {
                    assertThat(++actions).isLessThan(150);
                    var turn = rules.turn(state);
                    assertThat(board().hasReveal()).isFalse();
                    if (board().getPhase() == PHASE_GUESS) {
                        state = rules.timeout(state);
                    } else if (turn.player() > 0) {
                        act(turn.player(), 1, "ế".repeat(56) + actions);
                    } else if (board().getPhase() == PHASE_DISCUSSION) {
                        for (long player : board().getActiveList()) ready(player);
                    } else {
                        var choices = board().getCandidatesList();
                        var target = choices.get(random.nextInt(choices.size()));
                        for (long player : board().getActiveList()) {
                            if (player != target) vote(player, target);
                        }
                        state = rules.timeout(state);
                    }
                    assertThat(state.length).isLessThan(32768);
                    assertThat(rules.view(state).length).isLessThan(16384);
                }
                assertThat(board().getReveal().getSpiesCount()).isEqualTo(size >= 10 ? 3 : size >= 7 ? 2 : 1);
                assertThat(rules.scores(state, roster)).hasSize(size);
            }
        }
    }

    private static final List<Long> SIX = LongStream.rangeClosed(21, 26).boxed().toList();

    @Test
    void everyRosterHasPublicTotalsButOnlyWhiteGetsAnEmptyCard() throws Exception {
        for (int n = 3; n <= 12; n++) {
            var roster = LongStream.range(1, n + 1).boxed().toList();
            state = rules.begin(roster);
            int spies = n >= 10 ? 3 : n >= 7 ? 2 : 1;
            int white = n >= 6 ? 1 : 0;
            assertThat(board().getCitizenCount()).isEqualTo(n - spies - white);
            assertThat(board().getSpyCount()).isEqualTo(spies);
            assertThat(board().getWhiteCount()).isEqualTo(white);
            assertThat(board().hasReveal()).isFalse();
            for (long id : roster) {
                boolean isWhite = white == 1 && id == spies + 1;
                assertThat(hand(id).getMrWhite()).isEqualTo(isWhite);
                assertThat(hand(id).getWord()).isEqualTo(isWhite ? "" : id <= spies ? "Trà sữa" : "Cà phê");
            }
        }
    }

    @Test
    void onlyEliminatedWhiteCanGuessOnceWithoutLeakingTheAnswer() throws Exception {
        state = rules.begin(SIX);
        act(21, 3, "");
        act(22, 1, "Dễ tìm");
        discussUntilTimeout();
        vote(23, 22);
        state = rules.timeout(state);
        assertThat(board().getPhase()).isEqualTo(PHASE_GUESS);
        assertThat(rules.turn(state).player()).isEqualTo(22);
        assertThat(rules.turn(state).millis()).isEqualTo(20_000);
        assertThat(rules.speakers(state)).doesNotContain(22L);
        assertThatIllegalArgumentException().isThrownBy(() -> act(21, 6, "Cà phê"));
        assertThatIllegalArgumentException().isThrownBy(() -> act(22, 6, "  "));
        var before = state;
        act(22, 6, "Sai rồi");
        assertThat(state).isEqualTo(rules.timeout(before));
        assertThat(board().getPhase()).isEqualTo(PHASE_CLUE);
        assertThat(new String(rules.view(state), UTF_8)).doesNotContain("Sai rồi", "Cà phê");
        assertThatIllegalArgumentException().isThrownBy(() -> act(22, 6, "Cà phê"));
        state = before;
        act(22, 6, " CA phe ");
        assertThat(board().getReveal().getOutcome()).isEqualTo(OUTCOME_MR_WHITE);
        assertThat(board().getReveal().getMrWhite()).isEqualTo(22);
        assertThat(rules.scores(state, SIX)).isEqualTo(Map.of(21L, 0, 22L, 1, 23L, 0, 24L, 0, 25L, 0, 26L, 0));
    }

    @Test
    void whiteStillInPlayKeepsSpySideAliveAndTimeoutSettlesRound() throws Exception {
        state = rules.begin(SIX);
        discussUntilTimeout();
        vote(23, 21);
        state = rules.timeout(state);
        assertThat(board().getPhase()).isEqualTo(PHASE_CLUE);
        assertThat(board().getCitizenCount()).isEqualTo(4);
        discussUntilTimeout();
        vote(23, 22);
        state = rules.timeout(state);
        assertThat(board().getPhase()).isEqualTo(PHASE_GUESS);
        state = rules.timeout(state);
        assertThat(board().getReveal().getOutcome()).isEqualTo(OUTCOME_CITIZENS);
    }
}
