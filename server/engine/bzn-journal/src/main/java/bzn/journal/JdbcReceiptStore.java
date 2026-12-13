package bzn.journal;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;

final class JdbcReceiptStore implements ReceiptStore {
    private final DataSource ds;

    JdbcReceiptStore(DataSource ds) {
        this.ds = ds;
    }

    @Override
    public boolean archive(long room, String node, long epoch, long throughSeq, List<StoredReceipt> receipts) {
        try (var c = ds.getConnection()) {
            c.setAutoCommit(false);
            try (var fence = c.prepareStatement("""
                        SELECT 1 FROM room_head
                        WHERE room_id=? AND owner_node=? AND owner_epoch=? AND last_seq>=? FOR SHARE
                        """);
                 var insert = c.prepareStatement("""
                        INSERT INTO room_receipt(room_id,action_id,user_id,transfer_id,kind,intent_seq,input_hash,reply)
                        VALUES (?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                        """)) {
                fence.setQueryTimeout(3);
                fence.setLong(1, room);
                fence.setString(2, node);
                fence.setLong(3, epoch);
                fence.setLong(4, throughSeq);
                try (var rs = fence.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        return false;
                    }
                }
                insert.setQueryTimeout(3);
                for (var r : receipts) {
                    if (r.intentSeq() > throughSeq) {
                        throw new IllegalStateException("Biên nhận vượt vị trí đã ghi");
                    }
                    insert.setLong(1, room);
                    insert.setObject(2, r.actionId());
                    insert.setLong(3, r.userId());
                    insert.setObject(4, r.transferId());
                    insert.setShort(5, r.kind());
                    insert.setLong(6, r.intentSeq());
                    insert.setBytes(7, r.inputHash());
                    insert.setBytes(8, r.reply());
                    insert.addBatch();
                }
                // Có thể lần trước đã commit nhưng mất phản hồi. Không coi trùng khoá là đủ.
                for (int count : insert.executeBatch()) {
                    if (count != 1) {
                        var keys = receipts.stream().map(r -> new Key(r.actionId(), false)).toList();
                        var old = read(c, room, keys);
                        for (int i = 0; i < keys.size(); i++) {
                            if (!receipts.get(i).equals(old.get(keys.get(i)))) {
                                throw new IllegalStateException("Biên nhận đã lưu khác nội dung");
                            }
                        }
                        break;
                    }
                }
                c.commit();
                return true;
            } catch (SQLException | RuntimeException failure) {
                try {
                    c.rollback();
                } catch (SQLException rollback) {
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
        } catch (SQLException e) {
            throw new JournalUnavailableException(e);
        }
    }

    @Override
    public Map<Key, StoredReceipt> find(long room, List<Key> keys) {
        try (var c = ds.getConnection()) {
            return read(c, room, keys);
        } catch (SQLException e) {
            throw new JournalUnavailableException(e);
        }
    }

    private static Map<Key, StoredReceipt> read(Connection c, long room, List<Key> keys) throws SQLException {
        var actions = new HashSet<UUID>();
        var transfers = new HashSet<UUID>();
        keys.forEach(k -> (k.byTransfer() ? transfers : actions).add(k.id()));
        var found = new HashMap<Key, StoredReceipt>();
        try (var query = c.prepareStatement("""
                SELECT action_id,user_id,transfer_id,kind,intent_seq,input_hash,reply FROM room_receipt
                WHERE room_id=? AND (action_id=ANY(?) OR transfer_id=ANY(?))
                """)) {
            query.setQueryTimeout(3);
            query.setLong(1, room);
            query.setArray(2, c.createArrayOf("uuid", actions.toArray()));
            query.setArray(3, c.createArrayOf("uuid", transfers.toArray()));
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    var r = new StoredReceipt(rows.getObject(1, UUID.class), rows.getLong(2),
                            rows.getObject(3, UUID.class), rows.getShort(4), rows.getLong(5),
                            rows.getBytes(6), rows.getBytes(7));
                    if (actions.contains(r.actionId())) {
                        found.put(new Key(r.actionId(), false), r);
                    }
                    if (transfers.contains(r.transferId())) {
                        found.put(new Key(r.transferId(), true), r);
                    }
                }
            }
        }
        return Map.copyOf(found);
    }
}
