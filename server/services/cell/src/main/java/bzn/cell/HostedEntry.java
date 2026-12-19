package bzn.cell;

import static bzn.cell.HostedRooms.query;
import static bzn.protocol.common.v1alpha1.ErrorCode.*;

import bzn.cluster.room.StateRules;
import bzn.protocol.client.v1alpha1.RoomControl;
import bzn.protocol.client.v1alpha1.RoomRole;
import bzn.protocol.common.v1alpha1.ErrorCode;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

/** Giao dịch do HostedRooms sở hữu. Khóa ý định trước, khóa phòng sau. */
record HostedEntry(long room, UUID request, byte[] fingerprint, boolean replay, ErrorCode error) {
    private static HostedEntry reject(ErrorCode reason) {
        return new HostedEntry(0, null, null, false, reason);
    }

    static HostedEntry resolve(Connection c, Map<Long, HostedRooms.Binding> bindings,
            long target, long user, RoomControl cmd) throws SQLException {
        var entry = cmd.getEntry();
        long first = entry.getFirstRoom();
        int count = entry.getRoomCount();
        UUID request = HostedRooms.uuid(entry.getRequestId());
        boolean invite = !cmd.getInvitationId().isEmpty();
        if (request == null || first <= 0 || count <= 0 || count > 10000 || first > Long.MAX_VALUE - (count - 1)
                || target != 0 && (target < first || target - first >= count || cmd.getInviteOnly())
                || target == 0 && (invite || cmd.getRole() != RoomRole.ROOM_ROLE_PLAYER)
                || !invite && !cmd.getKey().isEmpty() || cmd.getRole() == RoomRole.ROOM_ROLE_UNSPECIFIED
                || cmd.getTarget() != 0 || cmd.getSeat() != 0 || cmd.getMatch() != 0
                || !cmd.getVoteId().isEmpty() || cmd.hasPlay() || !entry.getModuleId().matches("[a-z][a-z0-9-]{0,63}")
                || entry.getRulesVersion() <= 0) throw new IllegalArgumentException();
        byte[] fingerprint = HostedRooms.digest(ByteBuffer.allocate(8 + cmd.getSerializedSize())
                .putLong(target).put(cmd.toByteArray()).array());
        // Khóa dùng chung giữa các nút. Truy vấn biên nhận ở câu lệnh kế tiếp để thấy giao dịch vừa ghi.
        try (var q = query(c, "SELECT pg_advisory_xact_lock(hashtextextended(?::text, ?))", request, user)) {
            q.execute();
        }
        try (var q = query(c, """
                SELECT uuid_extract_timestamp(?::uuid) BETWEEN clock_timestamp()-interval '1 hour'
                    AND clock_timestamp()+interval '1 minute', e.fingerprint,e.room_id,e.group_id,e.membership_id
                FROM (SELECT 1) t LEFT JOIN hosted_entry e ON e.user_id=? AND e.request_id=?
                """, request, user, request); var r = q.executeQuery()) {
            r.next();
            if (!r.getBoolean(1)) return reject(ERROR_CODE_ACTION_EXPIRED);
            if (r.getBytes(2) != null) {
                if (!MessageDigest.isEqual(fingerprint, r.getBytes(2))) return reject(ERROR_CODE_DUPLICATE_ACTION_MISMATCH);
                try (var lock = query(c, "SELECT room_id FROM hosted_room WHERE room_id=? FOR UPDATE", r.getLong(3))) {
                    lock.execute();
                }
                try (var check = query(c, """
                        SELECT h.room_id FROM hosted_room h JOIN hosted_member p USING(room_id)
                        WHERE h.room_id=? AND h.group_id=? AND p.user_id=? AND p.membership_id=?
                          AND p.role IN ('PLAYER','OBSERVER') AND p.idle_until>clock_timestamp()
                        """, r.getLong(3), r.getObject(4), user, r.getObject(5)); var row = check.executeQuery()) {
                    if (!row.next()) return reject(ERROR_CODE_STALE_STATE);
                }
                return new HostedEntry(r.getLong(3), request, fingerprint, true, null);
            }
        }
        String selection = target == 0
                ? " AND h.host_id IS NULL AND NOT h.active ORDER BY h.room_id LIMIT 1 FOR UPDATE OF h SKIP LOCKED"
                : " FOR UPDATE OF h";
        try (var q = query(c, """
                SELECT h.room_id,m.binding_id FROM hosted_room h JOIN room_module m USING(room_id)
                JOIN room_head o USING(room_id) JOIN node_lease l ON l.node_id=o.owner_node
                WHERE h.room_id BETWEEN ? AND ? AND m.module_id=? AND m.rules_version=?
                  AND h.season='' AND m.accepting AND NOT m.draining AND m.closed_at IS NULL
                  AND l.expires_at>clock_timestamp() AND NOT EXISTS(SELECT FROM room_faulted f WHERE f.room_id=h.room_id)
                  AND NOT EXISTS(SELECT FROM duel_table d WHERE d.room_id=h.room_id)
                """ + selection, target == 0 ? first : target, target == 0 ? first + (count - 1) : target,
                entry.getModuleId(), entry.getRulesVersion()); var r = q.executeQuery()) {
            if (!r.next()) return reject(target == 0 ? ERROR_CODE_STALE_STATE : ERROR_CODE_UNAVAILABLE);
            long room = r.getLong(1);
            var binding = bindings.get(room);
            if (binding == null || !binding.module().equals(entry.getModuleId())
                    || !(binding.rules() instanceof StateRules.HostStart)
                    || binding.rules().version() != entry.getRulesVersion()
                    || binding.pin() != null && !binding.pin().equals(r.getObject(2))) return reject(ERROR_CODE_UNAVAILABLE);
            return new HostedEntry(room, request, fingerprint, false, null);
        }
    }

    ErrorCode complete(Connection c, long user) throws SQLException {
        try (var q = query(c, """
                SELECT h.group_id,p.membership_id,NOT h.active AND p.role='PLAYER' AND NOT EXISTS(
                     SELECT FROM lobby_seat WHERE room_id=h.room_id AND user_id=p.user_id AND released_ms IS NULL),
                     (SELECT n FROM generate_series(0,s.capacity-1) n WHERE NOT EXISTS(
                         SELECT FROM lobby_seat WHERE room_id=h.room_id AND position=n AND released_ms IS NULL)
                         ORDER BY n LIMIT 1)
                FROM hosted_room h JOIN room_seating s USING(room_id) JOIN hosted_member p USING(room_id)
                WHERE h.room_id=? AND p.user_id=? AND p.role IN ('PLAYER','OBSERVER') AND p.idle_until>clock_timestamp()
                FOR UPDATE OF s
                """, room, user); var r = q.executeQuery()) {
            if (!r.next()) return ERROR_CODE_STALE_STATE;
            if (r.getBoolean(3)) {
                if (r.getObject(4) == null) return ERROR_CODE_STALE_STATE;
                try (var take = query(c, """
                        SELECT bzn_hosted_act(?,?,'TAKE_SEAT',0,'UNSPECIFIED',NULL,NULL,0,NULL,NULL,false,?,?)
                        """, room, user, r.getInt(4), r.getObject(2)); var result = take.executeQuery()) {
                    result.next();
                    if (result.getInt(1) != 0) return ErrorCode.forNumber(result.getInt(1));
                }
            }
            try (var save = query(c, """
                    INSERT INTO hosted_entry(user_id,request_id,fingerprint,room_id,group_id,membership_id)
                    VALUES(?,?,?,?,?,?)
                    """, user, request, fingerprint, room, r.getObject(1), r.getObject(2))) {
                save.executeUpdate();
            }
        }
        return null;
    }

    static boolean prune(Connection c) throws SQLException {
        try (var q = query(c, """
                DELETE FROM hosted_entry WHERE (user_id,request_id) IN
                    (SELECT user_id,request_id FROM hosted_entry
                     WHERE created_at<statement_timestamp()-interval '2 hours'
                     ORDER BY created_at LIMIT 1000 FOR UPDATE SKIP LOCKED)
                """)) {
            return q.executeUpdate() == 1000;
        }
    }
}
