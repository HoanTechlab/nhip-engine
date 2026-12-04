package bzn.cluster.dst;

import bzn.cluster.room.BetIntent;
import bzn.cluster.room.BetLedger;
import bzn.cluster.room.BetLedger.Bet;
import bzn.cluster.room.BetLedger.Status;
import bzn.cluster.room.BetRoomCodec;
import bzn.cluster.room.RoomHost.BetReply;
import bzn.journal.JournalEntry;
import bzn.journal.RoomHead;
import bzn.testkit.dst.InvariantViolation;
import bzn.testkit.dst.SimDb;
import bzn.testkit.wallet.FakeWalletBook;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Bộ kiểm bất biến của S1. Dựng "bóng" của từng phòng bằng cách đọc journal trong DB giả sau mỗi bước, áp đúng luật
 * {@link BetLedger#apply}, và đối chiếu với ví và với những gì client đã được trả lời.
 * <ol>
 *   <li>Journal liền mạch, thế hệ không giảm theo seq, không vượt thế hệ của room_head.</li>
 *   <li>Luật phòng: một ý định cho mỗi actionId, một kết quả cho mỗi vé, không có ý định khi ván đã khoá.</li>
 *   <li>Journal trước ví: ví chỉ nhận hold cho ý định đã commit (đúng nội dung), cancel cho vé đã bị quyết định loại.</li>
 *   <li>Không quyết định trái ngược: vé BET_HELD thì ví luôn giữ tiền; vé REJECTED/EXCLUDED thì ví không giữ.</li>
 *   <li>Trả lời cuối cùng cho client khớp journal, không đổi; CLOSED thì actionId đó không bao giờ có ý định.</li>
 *   <li>Cuối kịch bản (sau giai đoạn yên): mọi vé đã có kết quả, mọi lệnh client đã có trả lời cuối, ví giữ tiền đúng
 *       bằng tập vé BET_HELD.</li>
 * </ol>
 */
final class Checker {

    private static final class Shadow {
        final BetLedger ledger = new BetLedger();
        long checkedSeq;
        long lastEpoch;
    }

    private final SimDb db;
    private final FakeWalletBook book;
    private final Map<Long, Shadow> rooms = new LinkedHashMap<>();
    private final Map<UUID, Long> transferRoom = new LinkedHashMap<>();
    private final Set<UUID> closedActions = new HashSet<>();

    Checker(SimDb db, List<Long> roomIds, FakeWalletBook book) {
        this.db = db;
        this.book = book;
        roomIds.forEach(r -> rooms.put(r, new Shadow()));
        book.setListener(this::onWalletTransition);
    }

    void afterStep() {
        for (var e : rooms.entrySet()) {
            long room = e.getKey();
            Shadow s = e.getValue();
            RoomHead head = db.peek(SimJournal.headKey(room), RoomHead.class).orElseThrow();
            if (head.lastSeq() < s.checkedSeq) {
                throw new InvariantViolation("room " + room + ": last_seq went back " + s.checkedSeq + " -> "
                        + head.lastSeq());
            }
            for (long seq = s.checkedSeq + 1; seq <= head.lastSeq(); seq++) {
                long q = seq;
                JournalEntry entry = db.peek(SimJournal.entryKey(room, seq), JournalEntry.class)
                        .orElseThrow(() -> new InvariantViolation("room " + room + ": journal gap at seq " + q));
                if (entry.epoch() < s.lastEpoch) {
                    throw new InvariantViolation("room " + room + ": epoch went back at seq " + seq + ": "
                            + s.lastEpoch + " -> " + entry.epoch() + " (write by a fenced owner)");
                }
                if (entry.epoch() > head.ownerEpoch()) {
                    throw new InvariantViolation("room " + room + ": entry epoch above head at seq " + seq);
                }
                try {
                    s.ledger.apply(entry);
                } catch (IllegalStateException ex) {
                    throw new InvariantViolation("room " + room + " seq " + seq + ": " + ex.getMessage());
                }
                s.lastEpoch = entry.epoch();
                s.checkedSeq = seq;
                afterApply(room, s, entry);
            }
        }
    }

    private void afterApply(long room, Shadow s, JournalEntry e) {
        byte[] p = e.payload();
        switch (e.kind()) {
            case BetRoomCodec.BET_INTENT -> {
                BetIntent i = BetRoomCodec.readIntent(p);
                if (closedActions.contains(i.actionId())) {
                    throw new InvariantViolation("room " + room + ": intent for action " + i.actionId()
                            + " after the client was told CLOSED");
                }
                transferRoom.put(i.transferId(), room);
            }
            case BetRoomCodec.BET_HELD -> {
                UUID t = BetRoomCodec.readTransferId(p);
                if (!book.holds(t)) {
                    throw new InvariantViolation("room " + room + ": BET_HELD " + t + " but wallet has "
                            + book.transfer(t));
                }
            }
            case BetRoomCodec.BET_REJECTED, BetRoomCodec.BET_EXCLUDED -> {
                UUID t = BetRoomCodec.readTransferId(p);
                if (book.holds(t)) {
                    throw new InvariantViolation("room " + room + ": " + BetRoomCodec.describe(e.kind(), p)
                            + " but wallet holds money");
                }
            }
            default -> { }
        }
    }

    private Optional<Bet> bet(UUID transferId) {
        Long room = transferRoom.get(transferId);
        return room == null ? Optional.empty() : rooms.get(room).ledger.byTransfer(transferId);
    }

    void beforeHold(long room, BetIntent intent) {
        Bet b = rooms.get(room).ledger.byTransfer(intent.transferId()).orElseThrow(() -> new InvariantViolation(
                "wallet hold before the intent was journaled: " + intent));
        if (!b.intent().equals(intent)) {
            throw new InvariantViolation("wallet hold differs from journal: " + intent + " vs " + b.intent());
        }
    }

    void beforeCancel(long room, UUID transferId) {
        Bet b = rooms.get(room).ledger.byTransfer(transferId).orElseThrow(() -> new InvariantViolation(
                "wallet cancel for a transfer not in the journal: " + transferId));
        if (b.status() != Status.EXCLUDING && b.status() != Status.EXCLUDED) {
            throw new InvariantViolation("wallet cancel without a journaled exclude decision: " + b);
        }
    }

    /** Lệnh ví đến từ một chủ đã bị rào (chỉ để đếm). */
    boolean stale(long room, long senderEpoch) {
        return senderEpoch < db.peek(SimJournal.headKey(room), RoomHead.class).orElseThrow().ownerEpoch();
    }

    private void onWalletTransition(UUID t, FakeWalletBook.State from, FakeWalletBook.Transfer to) {
        Optional<Bet> b = bet(t);
        if (b.isEmpty()) {
            if (to.state() == FakeWalletBook.State.HELD) {
                throw new InvariantViolation("wallet holds money for a transfer not in any journal: " + t);
            }
            return;
        }
        Status s = b.get().status();
        if (s == Status.HELD && to.state() != FakeWalletBook.State.HELD) {
            throw new InvariantViolation("wallet " + to.state() + " for a bet journaled HELD: " + b.get());
        }
        if ((s == Status.REJECTED || s == Status.EXCLUDED) && to.state() == FakeWalletBook.State.HELD) {
            throw new InvariantViolation("wallet HELD for a bet journaled " + s + ": " + b.get());
        }
    }

    /** Client nhận một trả lời cuối cùng. */
    void onClientFinal(long room, BetReply r) {
        Optional<Bet> b = rooms.get(room).ledger.byAction(r.actionId());
        switch (r.status()) {
            case HELD, REJECTED, EXCLUDED -> {
                Status want = Status.valueOf(r.status().name());
                if (b.isEmpty() || b.get().status() != want || !b.get().intent().transferId().equals(r.transferId())) {
                    throw new InvariantViolation("client told " + r + " but journal has " + b);
                }
            }
            case CLOSED -> {
                if (b.isPresent()) {
                    throw new InvariantViolation("client told CLOSED but journal has " + b.get());
                }
                closedActions.add(r.actionId());
            }
            default -> throw new InvariantViolation("unexpected final reply " + r);
        }
    }

    void finalCheck(Players players) {
        for (var e : rooms.entrySet()) {
            if (e.getValue().ledger.hasUnresolved()) {
                throw new InvariantViolation("room " + e.getKey() + ": unresolved bets after the calm period: "
                        + e.getValue().ledger.unresolved());
            }
            for (Bet b : e.getValue().ledger.bets()) {
                boolean holds = book.holds(b.intent().transferId());
                if ((b.status() == Status.HELD) != holds) {
                    throw new InvariantViolation("final: bet " + b + " but wallet holds=" + holds);
                }
            }
        }
        for (var t : book.transfers().entrySet()) {
            if (t.getValue().state() == FakeWalletBook.State.HELD
                    && bet(t.getKey()).map(b -> b.status() != Status.HELD).orElse(true)) {
                throw new InvariantViolation("final: wallet holds money for " + t.getKey() + " without BET_HELD");
            }
        }
        if (!players.pending().isEmpty()) {
            throw new InvariantViolation("final: client actions without a final answer: " + players.pending());
        }
    }

    long journalEntries() {
        return rooms.values().stream().mapToLong(s -> s.checkedSeq).sum();
    }
}
