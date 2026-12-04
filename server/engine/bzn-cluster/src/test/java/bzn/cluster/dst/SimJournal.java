package bzn.cluster.dst;

import bzn.cluster.room.JournalRecord;
import bzn.journal.JournalEntry;
import bzn.journal.RoomHead;
import bzn.journal.RoomLoad;
import bzn.journal.Snapshot;
import bzn.testkit.dst.SimDb;
import java.util.ArrayList;
import java.util.List;

/**
 * Mô hình trong {@link SimDb} của các hàm SQL journal V1/V2 (bzn_room_fence, bzn_journal_append, bzn_node_renew,
 * bzn_rooms_to_claim, bzn_room_release và phép đọc phục hồi). Mỗi hàm là một transaction nguyên tử.
 */
final class SimJournal {

    /** Lỗi cài cố ý ở nơi ghi. */
    enum AppendMode { CHECKED, UNCHECKED }

    record Lease(long expiresAt) {
    }

    record Members(List<String> nodes) {
        Members {
            nodes = List.copyOf(nodes);
        }
    }

    record Rooms(List<Long> ids) {
        Rooms {
            ids = List.copyOf(ids);
        }
    }

    record Scan(List<String> live, List<RoomHead> toClaim) {
        Scan {
            live = List.copyOf(live);
            toClaim = List.copyOf(toClaim);
        }
    }

    private SimJournal() {
    }

    static String headKey(long room) {
        return "head:" + room;
    }

    static String entryKey(long room, long seq) {
        return String.format("j:%d:%012d", room, seq);
    }

    static void setup(SimDb.Tx tx, List<String> nodes, List<Long> rooms) {
        tx.put("members", new Members(nodes));
        tx.put("rooms", new Rooms(rooms));
        for (long r : rooms) {
            tx.put(headKey(r), new RoomHead(r, null, 0, 0));
        }
    }

    private static RoomHead head(SimDb.Tx tx, long room) {
        return tx.get(headKey(room), RoomHead.class).orElseThrow(() -> new IllegalStateException("no room " + room));
    }

    static Long fence(SimDb.Tx tx, long room, String node, long seen) {
        RoomHead h = head(tx, room);
        if (h.ownerEpoch() != seen) {
            return null;
        }
        tx.put(headKey(room), new RoomHead(room, node, seen + 1, h.lastSeq()));
        return seen + 1;
    }

    static Long append(SimDb.Tx tx, AppendMode mode, long room, long epoch, long expected, JournalRecord rec) {
        RoomHead h = head(tx, room);
        if (mode == AppendMode.CHECKED && (h.ownerEpoch() != epoch || h.lastSeq() != expected)) {
            return null;
        }
        long seq = h.lastSeq() + 1;
        tx.put(headKey(room), new RoomHead(room, h.ownerNode(), h.ownerEpoch(), seq));
        tx.put(entryKey(room, seq), new JournalEntry(seq, epoch, rec.recordId(), rec.kind(), rec.payload()));
        return seq;
    }

    static RoomLoad load(SimDb.Tx tx, long room, long afterSeq) {
        RoomHead h = head(tx, room);
        Snapshot snap = afterSeq == 0
                ? tx.get("snap:" + room, Snapshot.class).filter(s -> s.seq() <= h.lastSeq()).orElse(null)
                : null;
        long from = snap != null ? snap.seq() : afterSeq;
        List<JournalEntry> entries = new ArrayList<>();
        for (long s = from + 1; s <= h.lastSeq(); s++) {
            long seq = s;
            entries.add(tx.get(entryKey(room, s), JournalEntry.class)
                    .orElseThrow(() -> new IllegalStateException("missing entry " + room + "/" + seq)));
        }
        return new RoomLoad(h, snap, entries);
    }

    static Boolean saveSnapshot(SimDb.Tx tx, long room, Snapshot s) {
        var existing = tx.get("snap:" + room, Snapshot.class);
        if (existing.isEmpty() || existing.get().seq() < s.seq()) {
            tx.put("snap:" + room, s);
        }
        return Boolean.TRUE;
    }

    static Boolean release(SimDb.Tx tx, long room, String node, long epoch) {
        RoomHead h = head(tx, room);
        if (h.ownerEpoch() == epoch && node.equals(h.ownerNode())) {
            tx.put(headKey(room), new RoomHead(room, null, epoch, h.lastSeq()));
            return Boolean.TRUE;
        }
        return Boolean.FALSE;
    }

    static Boolean renew(SimDb.Tx tx, String node, long ttlMillis) {
        tx.put("lease:" + node, new Lease(tx.now() + ttlMillis));
        return Boolean.TRUE;
    }

    private static boolean alive(SimDb.Tx tx, String node) {
        return tx.get("lease:" + node, Lease.class).map(l -> l.expiresAt() > tx.now()).orElse(false);
    }

    static Scan scan(SimDb.Tx tx, String node) {
        List<String> live = new ArrayList<>();
        for (String n : tx.get("members", Members.class).orElseThrow().nodes()) {
            if (alive(tx, n)) {
                live.add(n);
            }
        }
        List<RoomHead> toClaim = new ArrayList<>();
        for (long r : tx.get("rooms", Rooms.class).orElseThrow().ids()) {
            RoomHead h = head(tx, r);
            if (h.ownerNode() == null || h.ownerNode().equals(node) || !alive(tx, h.ownerNode())) {
                toClaim.add(h);
            }
        }
        return new Scan(live, toClaim);
    }
}
