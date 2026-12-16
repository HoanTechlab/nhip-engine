package bzn.journal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import javax.sql.DataSource;

/** {@link JournalStore} trên PostgreSQL, dùng các hàm SQL trong migration journal. */
public final class JdbcJournalStore implements JournalStore {

    private final DataSource ds;
    private final DataSource leases;
    private final Map<Long, UUID> bindings;
    private final ReceiptStore receipts;

    public JdbcJournalStore(DataSource ds) {
        this(ds, Map.of());
    }

    public JdbcJournalStore(DataSource ds, Map<Long, UUID> bindings) {
        this(ds, bindings, ds);
    }

    /** Nguồn gia hạn riêng trỏ cùng CSDL, không tranh kết nối với lô ghi hoặc lượt đọc chậm. */
    public JdbcJournalStore(DataSource ds, Map<Long, UUID> bindings, DataSource leases) {
        this.leases = leases;
        this.bindings = Map.copyOf(bindings);
        this.ds = ds;
        receipts = new JdbcReceiptStore(ds);
    }

    @Override
    public ReceiptStore receipts() {
        return receipts;
    }

    @Override
    public void createRoom(long roomId) {
        exec("SELECT bzn_room_create(?)", ps -> ps.setLong(1, roomId));
    }

    @Override
    public OptionalLong fence(long roomId, String node, long seenEpoch) {
        return queryLong("SELECT bzn_room_fence(?, ?, ?, ?::uuid)", ps -> {
            ps.setLong(1, roomId);
            ps.setString(2, node);
            ps.setLong(3, seenEpoch);
            ps.setObject(4, bindings.get(roomId));
        });
    }

    @Override
    public Optional<RoomHead> head(long roomId) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT owner_node, owner_epoch, last_seq FROM room_head WHERE room_id = ?")) {
            ps.setLong(1, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? Optional.of(new RoomHead(roomId, rs.getString(1), rs.getLong(2), rs.getLong(3)))
                        : Optional.empty();
            }
        } catch (SQLException e) {
            throw new JournalUnavailableException(e);
        }
    }

    @Override
    public Access access(long roomId, long user, long issuedMs) {
        try (var c = ds.getConnection(); var q = c.prepareStatement("""
                SELECT h.owner_node,h.owner_epoch,h.last_seq,
                       bzn_player_allowed(?,?) AND (x.room_id IS NULL OR a.membership_id IS NOT NULL),
                       coalesce(m.accepting,true),a.membership_id
                FROM room_head h LEFT JOIN room_module m USING(room_id)
                LEFT JOIN hosted_room x ON x.room_id=h.room_id
                LEFT JOIN hosted_member a ON a.room_id=x.room_id AND a.user_id=?
                  AND a.role IN ('PLAYER','OBSERVER') AND a.idle_until>statement_timestamp()
                WHERE h.room_id=?
                """)) {
            q.setLong(1, user);
            q.setLong(2, issuedMs);
            q.setLong(3, user);
            q.setLong(4, roomId);
            try (var r = q.executeQuery()) {
                if (!r.next()) return new Access(Optional.empty(), false, false);
                var owner = new RoomHead(roomId, r.getString(1), r.getLong(2), r.getLong(3));
                return new Access(Optional.of(owner), r.getBoolean(4), r.getBoolean(5), r.getObject(6, UUID.class));
            }
        } catch (SQLException e) {
            throw new JournalUnavailableException(e);
        }
    }

    @Override
    public List<Access> accesses(List<AccessKey> keys) {
        if (keys.size() < 2) return JournalStore.super.accesses(keys);
        if (keys.size() > 64) throw new IllegalArgumentException("Lô kiểm quyền quá lớn");
        try (var c = ds.getConnection(); var q = c.prepareStatement("""
                SELECT k.ord,h.room_id,h.owner_node,h.owner_epoch,h.last_seq,
                       bzn_player_allowed(k.player,k.issued) AND (x.room_id IS NULL OR a.membership_id IS NOT NULL),
                       coalesce(m.accepting,true),a.membership_id
                FROM unnest(?::bigint[],?::bigint[],?::bigint[]) WITH ORDINALITY AS k(room,player,issued,ord)
                LEFT JOIN room_head h ON h.room_id=k.room
                LEFT JOIN room_module m ON m.room_id=h.room_id
                LEFT JOIN hosted_room x ON x.room_id=h.room_id
                LEFT JOIN hosted_member a ON a.room_id=x.room_id AND a.user_id=k.player
                  AND a.role IN ('PLAYER','OBSERVER') AND a.idle_until>statement_timestamp()
                ORDER BY k.ord
                """)) {
            q.setArray(1, c.createArrayOf("int8", keys.stream().map(AccessKey::roomId).toArray(Long[]::new)));
            q.setArray(2, c.createArrayOf("int8", keys.stream().map(AccessKey::user).toArray(Long[]::new)));
            q.setArray(3, c.createArrayOf("int8", keys.stream().map(AccessKey::issuedMs).toArray(Long[]::new)));
            var result = new ArrayList<Access>(keys.size());
            try (var r = q.executeQuery()) {
                while (r.next()) {
                    int i = result.size();
                    if (i >= keys.size() || r.getInt(1) != i + 1) throw new SQLException("Sai thứ tự kiểm quyền");
                    long room = r.getLong(2);
                    if (r.wasNull()) {
                        result.add(new Access(Optional.empty(), false, false));
                    } else {
                        if (room != keys.get(i).roomId()) throw new SQLException("Sai phòng khi kiểm quyền");
                        var owner = new RoomHead(room, r.getString(3), r.getLong(4), r.getLong(5));
                        result.add(new Access(Optional.of(owner), r.getBoolean(6), r.getBoolean(7), r.getObject(8, UUID.class)));
                    }
                }
            }
            if (result.size() != keys.size()) throw new SQLException("Thiếu kết quả kiểm quyền");
            return result;
        } catch (SQLException e) {
            throw new JournalUnavailableException(e);
        }
    }

    @Override
    public int appendLimit() { return 64; }

    @Override
    public OptionalLong appendBatch(long roomId, long epoch, long expectedSeq, List<Write> rows) {
        int size = rows.size();
        if (size < 2 || size > appendLimit() || rows.stream().anyMatch(r -> r.kind() != rows.getFirst().kind())) {
            throw new IllegalArgumentException("Lô ghi không hợp lệ");
        }
        String args = String.join(",", java.util.Collections.nCopies(size, "?"));
        String sql = "SELECT bzn_journal_batch(?,?,?,?,ARRAY[" + args + "]::uuid[],ARRAY[" + args + "]::bytea[])";
        return queryLong(sql, ps -> {
            ps.setLong(1, roomId);
            ps.setLong(2, epoch);
            ps.setLong(3, expectedSeq);
            ps.setShort(4, rows.getFirst().kind());
            for (int i = 0; i < size; i++) {
                ps.setObject(5 + i, rows.get(i).recordId());
                ps.setBytes(5 + size + i, rows.get(i).payload());
            }
        });
    }

    @Override
    public OptionalLong append(long roomId, long epoch, long expectedSeq, UUID recordId, short kind, byte[] payload) {
        return queryLong("SELECT bzn_journal_append(?, ?, ?, ?, ?, ?)", ps -> {
            ps.setLong(1, roomId);
            ps.setLong(2, epoch);
            ps.setLong(3, expectedSeq);
            ps.setObject(4, recordId);
            ps.setShort(5, kind);
            ps.setBytes(6, payload);
        });
    }

    @Override
    public List<JournalEntry> readAfter(long roomId, long afterSeq) {
        try (Connection c = ds.getConnection()) {
            return readAfter(c, roomId, afterSeq);
        } catch (SQLException e) {
            throw new JournalUnavailableException(e);
        }
    }

    private static List<JournalEntry> readAfter(Connection c, long roomId, long afterSeq) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT seq, owner_epoch, record_id, kind, payload FROM room_journal WHERE room_id = ? AND seq > ? "
                        + "ORDER BY seq")) {
            ps.setLong(1, roomId);
            ps.setLong(2, afterSeq);
            List<JournalEntry> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new JournalEntry(rs.getLong(1), rs.getLong(2), rs.getObject(3, UUID.class),
                            rs.getShort(4), rs.getBytes(5)));
                }
            }
            return out;
        }
    }

    @Override
    public Optional<RoomLoad> load(long roomId, long afterSeq) {
        try (Connection c = ds.getConnection()) {
            boolean auto = c.getAutoCommit();
            int iso = c.getTransactionIsolation();
            c.setAutoCommit(false);
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try {
                RoomHead head;
                boolean resumeAfterDrain;
                // Ảnh chụp có thể đã bao gồm dấu trả phòng. Chủ mới có thể chết trước khi kịp mở ván.
                try (PreparedStatement ps = c.prepareStatement("""
                        SELECT h.owner_node, h.owner_epoch, h.last_seq,
                               CASE WHEN m.archetype='manual' AND m.accepting AND h.last_seq>0 THEN
                                   bzn_room_drained(h.room_id, (
                                       SELECT j.owner_epoch FROM room_journal j
                                       WHERE j.room_id=h.room_id AND j.seq=h.last_seq AND j.owner_epoch<h.owner_epoch
                                   ), h.last_seq)
                               ELSE false END
                        FROM room_head h LEFT JOIN room_module m USING(room_id) WHERE h.room_id=?
                        """)) {
                    ps.setLong(1, roomId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            c.rollback();
                            return Optional.empty();
                        }
                        head = new RoomHead(roomId, rs.getString(1), rs.getLong(2), rs.getLong(3));
                        resumeAfterDrain = rs.getBoolean(4);
                    }
                }
                Snapshot snap = null;
                long from = afterSeq;
                if (afterSeq == 0) {
                    try (PreparedStatement ps = c.prepareStatement("SELECT seq, owner_epoch, state FROM room_snapshot "
                            + "WHERE room_id = ? AND seq <= ? ORDER BY seq DESC LIMIT 1")) {
                        ps.setLong(1, roomId);
                        ps.setLong(2, head.lastSeq());
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                snap = new Snapshot(rs.getLong(1), rs.getLong(2), rs.getBytes(3));
                                from = snap.seq();
                            }
                        }
                    }
                }
                List<JournalEntry> entries = readAfter(c, roomId, from);
                long observedAt;
                try (var time = c.createStatement();
                     var rs = time.executeQuery("SELECT floor(extract(epoch FROM clock_timestamp()) * 1000)::bigint")) {
                    rs.next();
                    observedAt = rs.getLong(1);
                }
                c.commit();
                return Optional.of(new RoomLoad(head, snap, entries, observedAt, resumeAfterDrain));
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setTransactionIsolation(iso);
                c.setAutoCommit(auto);
            }
        } catch (SQLException e) {
            throw new JournalUnavailableException(e);
        }
    }

    @Override
    public boolean release(long roomId, String node, long epoch) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT bzn_room_release(?, ?, ?)")) {
            ps.setLong(1, roomId);
            ps.setString(2, node);
            ps.setLong(3, epoch);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        } catch (SQLException e) {
            throw new JournalUnavailableException(e);
        }
    }

    @Override
    public void recordFault(long roomId, long epoch, String node, String stage, String detail) {
        exec("INSERT INTO room_fault (room_id, owner_epoch, node_id, stage, detail) "
                + "SELECT h.room_id, h.owner_epoch, h.owner_node, ?, ? FROM room_head h "
                + "WHERE h.room_id = ? AND h.owner_node = ? AND h.owner_epoch > 0 AND (h.owner_epoch = ? OR ? = 0) "
                + "ON CONFLICT (room_id, owner_epoch) DO NOTHING", ps -> {
            ps.setString(1, stage);
            ps.setString(2, detail);
            ps.setLong(3, roomId);
            ps.setString(4, node);
            ps.setLong(5, epoch);
            ps.setLong(6, epoch);
        });
    }

    @Override
    public void saveSnapshot(long roomId, Snapshot snapshot) {
        exec("INSERT INTO room_snapshot (room_id, seq, owner_epoch, state) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT (room_id, seq) DO NOTHING", ps -> {
            ps.setLong(1, roomId);
            ps.setLong(2, snapshot.seq());
            ps.setLong(3, snapshot.epoch());
            ps.setBytes(4, snapshot.state());
        });
    }

    @Override
    public Optional<Snapshot> latestSnapshot(long roomId, long maxSeq) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT seq, owner_epoch, state FROM room_snapshot "
                     + "WHERE room_id = ? AND seq <= ? ORDER BY seq DESC LIMIT 1")) {
            ps.setLong(1, roomId);
            ps.setLong(2, maxSeq);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new Snapshot(rs.getLong(1), rs.getLong(2), rs.getBytes(3)))
                        : Optional.empty();
            }
        } catch (SQLException e) {
            throw new JournalUnavailableException(e);
        }
    }

    @Override
    public void renewNode(String node, String cell, int ttlMillis) {
        exec(leases, "SELECT bzn_node_renew(?, ?, ?)", ps -> {
            ps.setString(1, node);
            ps.setString(2, cell);
            ps.setInt(3, ttlMillis);
        });
    }

    @Override
    public List<String> liveNodes(String cell) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT bzn_live_nodes(?)")) {
            ps.setString(1, cell);
            List<String> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new JournalUnavailableException(e);
        }
    }

    @Override
    public List<RoomHead> roomsToClaim(String node) {
        return claimPlan(node).candidates();
    }

    @Override
    public ClaimPlan claimPlan(String node) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT h.room_id,h.owner_node,h.owner_epoch,h.last_seq,m.draining
                     FROM bzn_rooms_to_claim(?) h LEFT JOIN room_module m USING(room_id)
                     ORDER BY h.room_id
                     """)) {
            ps.setString(1, node);
            List<RoomHead> out = new ArrayList<>();
            var draining = new HashSet<Long>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new RoomHead(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4)));
                    if (rs.getBoolean(5)) draining.add(rs.getLong(1));
                }
            }
            return new ClaimPlan(out, draining);
        } catch (SQLException e) {
            throw new JournalUnavailableException(e);
        }
    }

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement ps) throws SQLException;
    }

    private void exec(String sql, Binder binder) {
        exec(ds, sql, binder);
    }

    private static void exec(DataSource source, String sql, Binder binder) {
        try (Connection c = source.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            binder.bind(ps);
            ps.execute();
        } catch (SQLException e) {
            throw new JournalUnavailableException(e);
        }
    }

    private OptionalLong queryLong(String sql, Binder binder) {
        try (Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            binder.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                long v = rs.getLong(1);
                return rs.wasNull() ? OptionalLong.empty() : OptionalLong.of(v);
            }
        } catch (SQLException e) {
            if ("BZ003".equals(e.getSQLState())) return OptionalLong.empty();
            if ("BZ001".equals(e.getSQLState())) {
                throw new JournalAdmissionException(false, e);
            }
            if ("BZ002".equals(e.getSQLState())) {
                throw new JournalAdmissionException(true, e);
            }
            throw new JournalUnavailableException(e);
        }
    }
}
