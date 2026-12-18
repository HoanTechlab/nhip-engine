package bzn.games.spy;

import static bzn.protocol.spy.v1.Outcome.OUTCOME_CITIZENS;
import static bzn.protocol.spy.v1.Outcome.OUTCOME_DRAW;
import static bzn.protocol.spy.v1.Outcome.OUTCOME_MR_WHITE;
import static bzn.protocol.spy.v1.Outcome.OUTCOME_SPIES;
import static bzn.protocol.spy.v1.Phase.PHASE_CLUE;
import static bzn.protocol.spy.v1.Phase.PHASE_DISCUSSION;
import static bzn.protocol.spy.v1.Phase.PHASE_GUESS;
import static bzn.protocol.spy.v1.Phase.PHASE_OVER;
import static bzn.protocol.spy.v1.Phase.PHASE_RUNOFF;
import static bzn.protocol.spy.v1.Phase.PHASE_VOTE;
import static java.nio.charset.StandardCharsets.UTF_8;

import bzn.cluster.room.StateRules;
import bzn.protocol.spy.v1.Board;
import bzn.protocol.spy.v1.Clue;
import bzn.protocol.spy.v1.Count;
import bzn.protocol.spy.v1.Hand;
import bzn.protocol.spy.v1.Outcome;
import bzn.protocol.spy.v1.Reveal;
import bzn.protocol.spy.v1.SavedMatch;
import bzn.protocol.spy.v1.Tally;
import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/** Không giữ trạng thái của trận ở đối tượng luật. Mỗi lệnh chỉ sửa bản sao dữ liệu đã lưu. */
final class SpyRules implements StateRules.Timed, StateRules.PlayerView, StateRules.Scored, StateRules.Voice,
        StateRules.Notices, StateRules.HostStart {
    private static final int MIN_PLAYERS = 3;
    private static final int DESCRIBE = 1, VOTE = 2, PASS = 3, READY_TO_VOTE = 4, CANCEL_VOTE = 5, GUESS = 6;
    private final List<List<String>> pairs;
    private final IntUnaryOperator random;

    SpyRules(List<List<String>> pairs, IntUnaryOperator random) {
        this.pairs = pairs;
        this.random = random;
    }

    @Override public int version() { return 5; }
    @Override public int minimumPlayers() { return MIN_PLAYERS; }
    // Vẫn đọc được bản lưu cũ, kể cả lượt bỏ phiếu đã mở theo luật 1.
    @Override public boolean readsVersion(int previous) { return previous >= 1 && previous <= version(); }
    @Override public byte[] initialState() { return new byte[0]; }

    @Override
    public byte[] begin(List<Long> players) {
        int n = players.size();
        require(n >= MIN_PLAYERS && n <= 12 && players.stream().allMatch(id -> id > 0)
                && players.stream().distinct().count() == n);
        var pair = pairs.get(random.applyAsInt(pairs.size()));
        int side = random.applyAsInt(2);
        var pool = new ArrayList<>(players);
        var game = SavedMatch.newBuilder().addAllPlayers(players).setTurn(1)
                .setCommonWord(pair.get(side)).setSpyWord(pair.get(1 - side));
        int spyCount = n >= 10 ? 3 : n >= 7 ? 2 : 1;
        for (int i = 0; i < spyCount; i++) {
            game.addSpies(pool.remove(random.applyAsInt(pool.size())));
        }
        int whiteCount = n >= 6 ? 1 : 0;
        if (whiteCount == 1) game.setMrWhite(pool.remove(random.applyAsInt(pool.size())));
        var order = new ArrayList<>(players);
        Collections.rotate(order, -random.applyAsInt(n));
        game.getBoardBuilder().setRound(1).setPhase(PHASE_CLUE).addAllActive(order)
                .setCitizenCount(pool.size()).setSpyCount(spyCount).setWhiteCount(whiteCount);
        return game.build().toByteArray();
    }

    private static SavedMatch read(byte[] state) {
        try {
            return SavedMatch.parseFrom(state);
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Lệnh Gián điệp không hợp lệ");
    }

    @Override public List<Long> speakers(byte[] state) { return read(state).getBoard().getActiveList(); }

    @Override public boolean finished(byte[] state) { return read(state).getBoard().hasReveal(); }

    @Override public byte[] view(byte[] state) { return read(state).getBoard().toByteArray(); }

    @Override
    public String openingNotice(byte[] publicState) {
        try {
            var board = Board.parseFrom(publicState);
            return "%d người chơi · %d Dân · %d Gián điệp · %d Mr. White".formatted(
                    board.getActiveCount(), board.getCitizenCount(), board.getSpyCount(), board.getWhiteCount());
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static String word(SavedMatch game, long id) {
        if (id == game.getMrWhite()) return "";
        return game.getSpiesList().contains(id) ? game.getSpyWord() : game.getCommonWord();
    }

    @Override
    public byte[] forPlayer(byte[] state, long user) {
        var game = read(state);
        if (!game.getPlayersList().contains(user) || game.getBoard().hasReveal()) return new byte[0];
        return Hand.newBuilder().setWord(word(game, user)).setMrWhite(user == game.getMrWhite())
                .setVotedFor(game.getBallotsOrDefault(user, 0L))
                .build().toByteArray();
    }

    @Override
    public Turn turn(byte[] state) {
        var game = read(state);
        var board = game.getBoard();
        return switch (board.getPhase()) {
            case PHASE_CLUE -> new Turn(game.getTurn(), board.getActive(game.getSpeaker()), 40_000);
            case PHASE_DISCUSSION -> new Turn(game.getTurn(), 0, 45_000);
            case PHASE_VOTE -> new Turn(game.getTurn(), 0, 25_000);
            case PHASE_RUNOFF -> new Turn(game.getTurn(), 0, 15_000);
            case PHASE_GUESS -> new Turn(game.getTurn(), game.getMrWhite(), 20_000);
            default -> throw new IllegalArgumentException("Không có lượt đang mở");
        };
    }

    @Override
    public boolean revisable(byte[] state) {
        var phase = read(state).getBoard().getPhase();
        return phase == PHASE_VOTE || phase == PHASE_RUNOFF;
    }

    @Override
    public Transition apply(byte[] state, long user, int command, byte[] payload) {
        var saved = read(state);
        var game = saved.toBuilder();
        var board = saved.getBoard();
        if (board.getPhase() == PHASE_GUESS) {
            require(user == saved.getMrWhite() && command == GUESS && payload.length <= 240
                    && ByteString.copyFrom(payload).isValidUtf8());
            String guess = fold(new String(payload, UTF_8));
            require(!guess.isEmpty());
            finishGuess(game, guess.equals(fold(saved.getCommonWord())));
            return new Transition(game.build().toByteArray(), new byte[0]);
        }
        require(board.getActiveList().contains(user));
        if (board.getPhase() == PHASE_CLUE) {
            require(board.getActive(saved.getSpeaker()) == user);
            if (command == PASS && payload.length == 0) describe(game, "");
            else {
                require(command == DESCRIBE);
                var text = clue(payload, word(saved, user), board);
                // Giữ đủ sáu vòng mô tả và phiếu phụ trong giới hạn 16 KiB của bảng công khai.
                require(saved.getPlayersCount() <= 8 || text.getBytes(UTF_8).length <= 180);
                describe(game, text);
            }
        } else if (board.getPhase() == PHASE_DISCUSSION) {
            require(command == READY_TO_VOTE && payload.length == 0 && !board.getReadyToVoteList().contains(user));
            var discussion = game.getBoardBuilder().addReadyToVote(user);
            if (discussion.getReadyToVoteCount() == discussion.getActiveCount()) openPoll(game);
        } else {
            require(board.getPhase() == PHASE_VOTE || board.getPhase() == PHASE_RUNOFF);
            if (command == CANCEL_VOTE) {
                require(payload.length == 0 && saved.containsBallots(user));
                game.removeBallots(user);
            } else {
                require(command == VOTE && payload.length > 0 && payload.length <= 19);
                long target = Long.parseLong(new String(payload, UTF_8));
                require(target != user && board.getCandidatesList().contains(target)
                        && saved.getBallotsOrDefault(user, 0L) != target);
                game.putBallots(user, target);
            }
            game.getBoardBuilder().setSubmitted(game.getBallotsCount());
        }
        return new Transition(game.build().toByteArray(), new byte[0]);
    }

    // Chỉ kiểm từ của chính người gửi. Từ chối theo từ đối phương sẽ cho phép dò từ bằng cách thử lệnh.
    private static String fold(String text) {
        return Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replace('đ', 'd').replaceAll("[^\\p{L}\\p{N}]", "");
    }

    // So theo cụm trọn chữ. Ví dụ "chơi" không phải "chó", nhưng "c.h.ó" vẫn là từ bị lộ.
    private static boolean mentions(String text, String secret) {
        var parts = text.split("[^\\p{L}\\p{M}\\p{N}]+");
        String key = fold(secret);
        for (int i = 0; i < parts.length; i++) {
            StringBuilder candidate = new StringBuilder();
            for (int j = i; j < parts.length && candidate.length() < key.length(); j++) {
                candidate.append(fold(parts[j]));
                if (key.contentEquals(candidate)) return true;
                if (!key.startsWith(candidate.toString())) break;
            }
        }
        return false;
    }

    private static String clue(byte[] data, String secret, Board board) {
        require(data.length <= 240 && ByteString.copyFrom(data).isValidUtf8());
        var text = Normalizer.normalize(new String(data, UTF_8), Normalizer.Form.NFC).strip();
        require(text.codePointCount(0, text.length()) <= 60 && text.matches("[\\p{L}\\p{M}\\p{N}\\p{P} ]+"));
        String key = fold(text);
        require(key.length() >= 2 && !mentions(text, secret));
        require(board.getCluesList().stream().noneMatch(c -> fold(c.getText()).equals(key)));
        return text;
    }

    @Override
    public byte[] timeout(byte[] state) {
        var game = read(state).toBuilder();
        switch (game.getBoard().getPhase()) {
            case PHASE_CLUE -> describe(game, "");
            case PHASE_DISCUSSION -> openPoll(game);
            case PHASE_VOTE, PHASE_RUNOFF -> closePoll(game);
            case PHASE_GUESS -> finishGuess(game, false);
            default -> throw new IllegalArgumentException("Không còn lượt");
        }
        return game.build().toByteArray();
    }

    private static void describe(SavedMatch.Builder game, String text) {
        var board = game.getBoardBuilder();
        board.addClues(Clue.newBuilder().setRound(board.getRound())
                .setPlayer(board.getActive(game.getSpeaker())).setText(text));
        game.setTurn(game.getTurn() + 1).setSpeaker(game.getSpeaker() + 1);
        if (game.getSpeaker() == board.getActiveCount()) {
            board.setPhase(PHASE_DISCUSSION);
        }
    }

    private static void openPoll(SavedMatch.Builder game) {
        game.setTurn(game.getTurn() + 1);
        var board = game.getBoardBuilder();
        board.clearReadyToVote().setPhase(PHASE_VOTE).addAllCandidates(board.getActiveList());
    }

    private static void closePoll(SavedMatch.Builder game) {
        var board = game.getBoardBuilder();
        boolean runoff = board.getPhase() == PHASE_RUNOFF;
        var tally = board.addTalliesBuilder().setRound(board.getRound()).setRunoff(runoff);
        int best = 0;
        var leaders = new ArrayList<Long>();
        for (long candidate : board.getCandidatesList()) {
            int votes = Collections.frequency(game.getBallotsMap().values(), candidate);
            tally.addCounts(Count.newBuilder().setCandidate(candidate).setVotes(votes));
            if (votes > best) {
                leaders.clear();
                best = votes;
            }
            if (votes > 0 && votes == best) leaders.add(candidate);
        }
        game.setTurn(game.getTurn() + 1).clearBallots();
        board.clearSubmitted().clearCandidates();
        if (!runoff && leaders.size() > 1) {
            board.setPhase(PHASE_RUNOFF).addAllCandidates(leaders);
            return;
        }
        var survivors = new ArrayList<>(board.getActiveList());
        Collections.rotate(survivors, -1);
        if (leaders.size() == 1) {
            tally.setEliminated(leaders.getFirst());
            survivors.remove(leaders.getFirst());
            game.clearStalled();
        } else {
            game.setStalled(game.getStalled() + 1);
        }
        board.clearActive().addAllActive(survivors);
        if (game.getMrWhite() != 0 && tally.getEliminated() == game.getMrWhite()) {
            board.setPhase(PHASE_GUESS);
            return;
        }
        settleRound(game);
    }

    private static void finishGuess(SavedMatch.Builder game, boolean correct) {
        game.setTurn(game.getTurn() + 1);
        if (correct) reveal(game, OUTCOME_MR_WHITE);
        else settleRound(game);
    }

    private static void settleRound(SavedMatch.Builder game) {
        var board = game.getBoardBuilder();
        var survivors = board.getActiveList();
        long spies = survivors.stream().filter(id -> id == game.getMrWhite() || game.getSpiesList().contains(id)).count();
        if (spies == 0) reveal(game, OUTCOME_CITIZENS);
        else if (2 * spies >= survivors.size()) reveal(game, OUTCOME_SPIES);
        else if (game.getStalled() >= 2 || board.getRound() >= 6) reveal(game, OUTCOME_DRAW);
        else {
            game.clearSpeaker();
            board.setRound(board.getRound() + 1).setPhase(PHASE_CLUE);
        }
    }

    private static void reveal(SavedMatch.Builder game, Outcome outcome) {
        game.getBoardBuilder().setPhase(PHASE_OVER).setReveal(Reveal.newBuilder().setOutcome(outcome)
                .addAllSpies(game.getSpiesList()).setMrWhite(game.getMrWhite())
                .setCommonWord(game.getCommonWord()).setSpyWord(game.getSpyWord()));
    }

    @Override
    public Map<Long, Integer> scores(byte[] state, List<Long> players) {
        var saved = read(state);
        require(saved.getBoard().hasReveal() && saved.getPlayersList().equals(players));
        Outcome result = saved.getBoard().getReveal().getOutcome();
        var scores = new HashMap<Long, Integer>();
        for (long id : players) {
            boolean spy = saved.getSpiesList().contains(id) || id == saved.getMrWhite();
            boolean won = switch (result) {
                case OUTCOME_MR_WHITE -> id == saved.getMrWhite();
                case OUTCOME_SPIES -> spy;
                case OUTCOME_CITIZENS -> !spy;
                default -> false;
            };
            scores.put(id, won ? 1 : 0);
        }
        return scores;
    }
}
