package bzn.cell;

import bzn.cluster.room.GameRules;
import bzn.cluster.room.RuleUpgrade;
import bzn.cluster.room.TableRules;
import bzn.cluster.room.StateRules;
import bzn.core.id.Uuid7Generator;
import bzn.journal.JdbcJournalStore;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;

/** Lệnh bảo trì ngoại tuyến. Nâng một phòng cho mỗi giao dịch, không tự mở nhận lệnh. */
final class PackageUpgrade {
    private PackageUpgrade() { }

    static void apply(DataSource source, long room, int previous, long expectedSeq, RoomCatalog.Binding next,
                      Uuid7Generator ids) throws SQLException {
        try (var c = source.getConnection()) {
            c.setAutoCommit(false);
            try {
                check(c, room, previous, expectedSeq, next);
                // Dòng chủ đã khoá. Kết nối chỉ đọc thấy ảnh và đuôi nhất quán, mọi ghi mới phải đợi.
                var load = new JdbcJournalStore(source).load(room, 0).orElseThrow();
                var event = RuleUpgrade.prepare(load, next.rules(), previous, ids.next());
                var pin = ids.next();
                try (var update = c.prepareStatement("""
                        UPDATE room_module SET rules_version=?,betting_ms=?,package_sha256=?,binding_id=?
                         WHERE room_id=? AND rules_version=? AND accepting=false
                        """);
                     var append = c.prepareStatement("""
                        WITH new_head AS (
                            UPDATE room_head SET last_seq=last_seq+1,owner_node=NULL,owner_epoch=owner_epoch+1,
                                                 updated_at=clock_timestamp() WHERE room_id=? AND last_seq=?
                            RETURNING room_id,last_seq,owner_epoch
                        )
                        INSERT INTO room_journal(day,room_id,seq,owner_epoch,record_id,kind,payload)
                        SELECT bzn_utc_today(),room_id,last_seq,owner_epoch,?,?,? FROM new_head
                        """)) {
                    update.setInt(1, next.version());
                    update.setLong(2, next.bettingMillis());
                    update.setString(3, next.sha());
                    update.setObject(4, pin);
                    update.setLong(5, room);
                    update.setInt(6, previous);
                    append.setLong(1, room);
                    append.setLong(2, expectedSeq);
                    append.setObject(3, event.recordId());
                    append.setShort(4, event.kind());
                    append.setBytes(5, event.payload());
                    if (update.executeUpdate() != 1 || append.executeUpdate() != 1) {
                        throw new IllegalStateException("Phòng đã thay đổi trong lúc nâng");
                    }
                }
                RoomCatalog.remember(c, room, next, pin);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** Gọi khi đã khoá room_module. Không đổi bộ luật khi còn người chờ nạp hoặc nhận tiền. */
    static void checkTable(Connection c, long room, GameRules next) throws SQLException {
        try (var q = c.prepareStatement("""
                SELECT EXISTS (SELECT FROM duel_entry e WHERE e.room_id=t.room_id
                                AND e.phase NOT IN ('CLOSED','DECLINED'))
                  FROM duel_table t WHERE t.room_id=?
                """)) {
            q.setLong(1, room);
            try (var row = q.executeQuery()) {
                if (row.next() && (row.getBoolean(1) || !(next instanceof TableRules))) {
                    throw new IllegalStateException("Cần luật bàn tương thích và hoàn hết ký quỹ trước khi đổi");
                }
            }
        }
    }

    private static void check(Connection c, long room, int previous, long seq, RoomCatalog.Binding next)
            throws SQLException {
        try (var query = c.prepareStatement("""
                SELECT m.module_id,m.rules_version,m.archetype,m.game_id,m.view_scope,m.accepting,h.last_seq,
                       EXISTS (SELECT FROM node_lease l WHERE l.node_id=h.owner_node AND l.expires_at>clock_timestamp())
                FROM room_module m JOIN room_head h USING(room_id)
                JOIN room_package_history r USING(room_id,rules_version,package_sha256,binding_id)
                JOIN room_rule_package p ON p.module_id=m.module_id AND p.rules_version=m.rules_version
                  AND p.package_sha256=m.package_sha256 AND p.archetype=m.archetype AND p.view_scope=m.view_scope
                WHERE m.room_id=? FOR UPDATE OF m,h
                """)) {
            query.setLong(1, room);
            try (var r = query.executeQuery()) {
                if (!r.next() || !next.module().equals(r.getString(1)) || previous != r.getInt(2)
                        || !next.type().equals(r.getString(3)) || next.game() != r.getLong(4)
                        || !next.scope().equals(r.getString(5)) || r.getBoolean(6) || seq != r.getLong(7)
                        || r.getBoolean(8)) {
                    throw new IllegalStateException("Cần đúng gói, vị trí, phòng bảo trì và không có chủ đang sống");
                }
            }
        }
        checkTable(c, room, next.rules());
        if (next.rules() instanceof StateRules state) {
            try (var history = c.prepareStatement("SELECT rules_version FROM room_package_history WHERE room_id=?")) {
                history.setLong(1, room);
                try (var r = history.executeQuery()) {
                    while (r.next()) {
                        if (!state.readsVersion(r.getInt(1))) {
                            throw new IllegalStateException("Không đọc được phiên bản trạng thái cũ");
                        }
                    }
                }
            }
        }
    }
}
