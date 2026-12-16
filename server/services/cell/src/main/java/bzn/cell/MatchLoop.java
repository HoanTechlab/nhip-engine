package bzn.cell;

import static bzn.cell.HostedRooms.query;

import bzn.cluster.room.StateRules;
import bzn.core.time.Clock;
import bzn.gateway.bus.NatsHeaders;
import bzn.journal.JournalStore;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.LiveInput;
import bzn.protocol.common.v1alpha1.ErrorCode;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Message;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;

/** Bộ lập lịch chung, không giữ một luồng hay một kết nối cơ sở dữ liệu cho mỗi phòng. */
public final class MatchLoop implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(MatchLoop.class.getName());
    private final DataSource db;
    private final Clock clock;
    private final io.nats.client.Connection bus;
    private final String node;
    private final BooleanSupplier region;
    private final Map<Long, HostedRooms.Binding> rules;
    private final Map<Long, List<LiveBatch.Sample>> waiting = new HashMap<>();
    private int pending;
    private final Map<Long, Long> retry = new ConcurrentHashMap<>();
    private final LobbyJobs jobs = new LobbyJobs("match", 2, 128, 1);
    private final java.util.concurrent.ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("match-clock").factory());

    public MatchLoop(DataSource db, io.nats.client.Connection bus, Map<Long, HostedRooms.Binding> rules,
                     String node, BooleanSupplier region, Clock clock) {
        this.clock = clock;
        this.db = db;
        this.bus = bus;
        this.node = node;
        this.region = region;
        this.rules = Map.copyOf(rules);
        if (rules.values().stream().anyMatch(b -> b.rules() instanceof StateRules.Timed
                || b.rules() instanceof StateRules.Realtime)) {
            worker.scheduleWithFixedDelay(this::scan, 0, 30, TimeUnit.MILLISECONDS);
        }
    }

    boolean realtime(long room) {
        var binding = rules.get(room);
        return binding != null && binding.rules() instanceof StateRules.Realtime;
    }

    ErrorCode offer(Message msg, Envelope frame, JournalStore.Access access, long user)
            throws InvalidProtocolBufferException {
        long id = frame.getRoom();
        var binding = rules.get(id);
        if (binding == null || !(binding.rules() instanceof StateRules.Realtime)
                || !access.permitted() || access.membership() == null
                || !access.membership().equals(HostedRooms.membership(msg))
                || !Long.toString(id).equals(msg.getHeaders().getFirst(NatsHeaders.JOINED_ROOM))) {
            return ErrorCode.ERROR_CODE_PERMISSION_DENIED;
        }
        var owner = access.owner().orElseThrow();
        if (!node.equals(owner.ownerNode()) || !region.getAsBoolean()) return ErrorCode.ERROR_CODE_ROOM_MOVED;
        if (frame.getBody().size() > 288) return ErrorCode.ERROR_CODE_INVALID_ARGUMENT;
        var sample = LiveInput.parseFrom(frame.getBody());
        if (sample.getSequence() <= 0 || sample.getMatch() <= 0 || sample.getPayload().size() > 256) {
            return ErrorCode.ERROR_CODE_INVALID_ARGUMENT;
        }
        synchronized (waiting) {
            if (worker.isShutdown() || pending >= 4096) return ErrorCode.ERROR_CODE_RATE_LIMITED;
            var queue = waiting.computeIfAbsent(id, ignored -> new ArrayList<>());
            if (queue.size() >= 512 || queue.stream().filter(s -> s.user() == user).count() >= 8) {
                return ErrorCode.ERROR_CODE_RATE_LIMITED;
            }
            queue.add(new LiveBatch.Sample(user, RequestUser.issued(msg), access.membership(), owner.ownerEpoch(),
                    sample, msg.getReplyTo(), clock.nanos()));
            pending++;
        }
        return null;
    }

    private List<LiveBatch.Sample> take(long room) {
        synchronized (waiting) {
            var batch = waiting.remove(room);
            if (batch == null) return List.of();
            pending -= batch.size();
            return batch;
        }
    }

    private void expire(boolean all) {
        var stale = new ArrayList<LiveBatch.Sample>();
        synchronized (waiting) {
            long now = clock.nanos();
            waiting.values().removeIf(batch -> {
                batch.removeIf(s -> {
                    if (!all && now - s.received() < 250_000_000L) return false;
                    stale.add(s);
                    return true;
                });
                return batch.isEmpty();
            });
            pending -= stale.size();
        }
        for (var s : stale) bus.publish(s.inbox(), LobbyRoutes.error(ErrorCode.ERROR_CODE_UNAVAILABLE).toByteArray());
    }

    private final java.util.Set<Long> scheduled = ConcurrentHashMap.newKeySet();

    // Tìm trận mới và trận vừa chuyển chủ. Phòng tốc độ cao tự đặt lần đánh thức kế tiếp sau commit.
    private void scan() {
        try {
            expire(false);
            if (!region.getAsBoolean()) return;
            try (var c = db.getConnection(); var q = query(c, """
                    SELECT a.room_id,a.match_no,h.owner_epoch,
                        a.due_ms-floor(extract(epoch FROM statement_timestamp())*1000)::bigint AS remaining
                    FROM hosted_match a JOIN room_head h USING(room_id)
                    WHERE a.stage='PLAYING' AND h.owner_node=?
                      AND a.due_ms<=floor(extract(epoch FROM statement_timestamp())*1000)::bigint+50
                      AND NOT EXISTS(SELECT FROM room_faulted f WHERE f.room_id=a.room_id)
                    ORDER BY a.due_ms,a.room_id
                    """, node); var r = q.executeQuery()) {
                while (r.next()) {
                    long room = r.getLong(1);
                    if (scheduled.size() < 1024 && rules.containsKey(room)
                            && retry.getOrDefault(room, Long.MIN_VALUE) <= clock.nanos() && scheduled.add(room)) {
                        schedule(room, r.getLong(2), r.getLong(3), r.getLong(4));
                    }
                }
            }
        } catch (SQLException | RuntimeException failure) {
            if (!worker.isShutdown()) LOG.log(System.Logger.Level.WARNING, "Không tra được lịch trận", failure);
        }
    }

    private void schedule(long room, long match, long epoch, long delay) {
        worker.schedule(() -> {
            if (!jobs.submit(room, () -> advance(room, match, epoch))) scheduled.remove(room);
        }, Math.max(0, delay), TimeUnit.MILLISECONDS);
    }

    private void advance(long room, long match, long epoch) {
        LiveBatch batch = null;
        boolean committed = false;
        try (var c = db.getConnection()) {
            if (!region.getAsBoolean() || worker.isShutdown()) return;
            c.setAutoCommit(false);
            try {
                try (var lock = query(c, """
                        SELECT set_config('lock_timeout','100ms',true) FROM hosted_room
                        WHERE room_id=? AND active AND last_match=? FOR UPDATE SKIP LOCKED
                        """, room, match); var r = lock.executeQuery()) {
                    if (!r.next()) return;
                }
                try (var q = query(c, """
                        SELECT a.players,a.season,a.match_no,a.version,a.private_state,a.module_id,a.binding_id,
                               a.rules_version,a.turn_no,a.tick_hz,a.tick_no,a.input_sequences,a.due_ms,
                               floor(extract(epoch FROM clock_timestamp())*1000)::bigint AS now_ms,
                               CASE WHEN a.tick_hz>0 THEN (
                                   SELECT string_agg(concat_ws('=',mbr.membership_id,p.revoked_ms),',')
                                   FROM hosted_member mbr LEFT JOIN player_access p USING(user_id)
                                   WHERE mbr.room_id=a.room_id AND mbr.role IN ('PLAYER','OBSERVER')
                                     AND mbr.idle_until>clock_timestamp() AND p.suspended IS NOT TRUE
                               ) END AS audience
                        FROM hosted_match a JOIN room_module m USING(room_id) JOIN room_head h USING(room_id)
                        WHERE a.room_id=? AND match_no=? AND a.stage='PLAYING' AND a.mode<>'WALLET'
                          AND a.due_ms<=floor(extract(epoch FROM clock_timestamp())*1000)
                          AND a.binding_id IS NOT DISTINCT FROM m.binding_id
                          AND a.module_id=m.module_id AND a.rules_version=m.rules_version
                          AND h.owner_node=? AND h.owner_epoch=?
                          AND EXISTS(SELECT FROM node_lease WHERE node_id=h.owner_node AND expires_at>clock_timestamp())
                          AND NOT EXISTS(SELECT FROM room_faulted WHERE room_id=a.room_id)
                        FOR SHARE OF h,m
                        """, room, match, node, epoch); var r = q.executeQuery()) {
                    if (!r.next()) return;
                    var binding = rules.get(room);
                    if (!binding.module().equals(r.getString("module_id"))
                            || !Objects.equals(binding.pin(), r.getObject("binding_id"))
                            || binding.rules().version() != r.getInt("rules_version")) {
                        throw new IllegalStateException("Sai phiên bản bộ luật");
                    }
                    if (r.getInt("tick_hz") > 0) {
                        batch = new LiveBatch(room, take(room), clock);
                        batch.run(c, r, binding, epoch);
                    } else {
                        var timed = (StateRules.Timed) binding.rules();
                        var next = timed.timeout(r.getBytes("private_state"));
                        if (!HostedRooms.transition(c, room, match, r.getLong("version"), null, binding,
                                HostedRooms.players(r), r.getString("season"), next, r.getLong("turn_no"), true)) return;
                    }
                }
                if (!region.getAsBoolean() || worker.isShutdown()) return;
                if (batch == null || batch.finished()) {
                    try (var q = query(c, """
                            SELECT FROM room_head h JOIN node_lease l ON l.node_id=h.owner_node
                            WHERE h.room_id=? AND h.owner_node=? AND h.owner_epoch=? AND l.expires_at>clock_timestamp()
                            """, room, node, epoch); var r = q.executeQuery()) {
                        if (!r.next()) return;
                    }
                }
                c.commit();
                committed = true;
                retry.remove(room);
            } finally {
                if (!committed) c.rollback();
            }
        } catch (SQLException | RuntimeException failure) {
            retry.put(room, clock.nanos() + 1_000_000_000L);
            LOG.log(System.Logger.Level.WARNING, "Sẽ thử lại đồng hồ phòng " + room, failure);
        } finally {
            try {
                if (batch != null) batch.publish(bus, committed);
            } finally {
                if (committed && batch != null && !batch.finished() && !worker.isShutdown()) {
                    schedule(room, match, epoch, batch.delayMillis());
                } else {
                    scheduled.remove(room);
                }
            }
        }
    }

    @Override public void close() {
        worker.shutdownNow();
        jobs.close();
        expire(true);
    }
}
