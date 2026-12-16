package bzn.gateway.bus;

import bzn.gateway.session.Session;
import bzn.gateway.wire.Frames;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.RoomMembership;
import bzn.protocol.client.v1alpha1.SystemOp;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Message;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Nhân sự kiện NATS ra các session. Mỗi user online có một subscription {@code user.<id>.out}; mỗi phòng có người
 * trong gateway này có đúng một subscription {@code room.<id>.out}, dù có bao nhiêu session cùng nghe.
 */
public final class EventRouter {

    private static final Logger log = LoggerFactory.getLogger(EventRouter.class);

    private static final class Fanout {
        final String subject;
        final Set<Session> sessions = new CopyOnWriteArraySet<>();

        Fanout(String subject) {
            this.subject = subject;
        }
    }

    private final NatsBus bus;
    private final ConcurrentHashMap<Long, Fanout> users = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Fanout> rooms = new ConcurrentHashMap<>();

    public EventRouter(NatsBus bus) {
        this.bus = bus;
    }

    /** Chạy trên luồng dispatcher của jnats. Chỉ phân tích subject để biết nhân tới nhóm nào. */
    public void onMessage(Message msg) {
        String subject = msg.getSubject();
        int dot = subject.indexOf('.');
        int end = subject.lastIndexOf('.');
        if (dot < 0 || end <= dot) {
            return;
        }
        long id;
        try {
            id = Long.parseUnsignedLong(subject, dot + 1, end, 10);
        } catch (NumberFormatException e) {
            return;
        }
        Fanout f = subject.startsWith("user.") ? users.get(id) : rooms.get(id);
        if (f == null) {
            return;
        }
        byte[] base;
        boolean live;
        try {
            Envelope event = Envelope.parseFrom(msg.getData());
            live = event.getOp() == SystemOp.SYSTEM_OP_LIVE_FRAME_VALUE
                    || event.getOp() == SystemOp.SYSTEM_OP_VOICE_EVENT_VALUE;
            if ((live || event.getOp() == SystemOp.SYSTEM_OP_TEAM_EVENT_VALUE) && (!subject.startsWith("room.")
                    || event.getRoom() != id || msg.getHeaders() == null
                    || msg.getHeaders().getFirst(NatsHeaders.AUDIENCE) == null)) return;
            base = Frames.stripSeq(event);
            if (subject.startsWith("user.") && event.getOp() == SystemOp.SYSTEM_OP_ROOM_REMOVED_VALUE) {
                long room = event.getRoom();
                String membership = RoomMembership.parseFrom(event.getBody()).getMembershipId();
                for (Session s : f.sessions) {
                    s.removed(room, membership, () -> unsubscribeRoom(room, s), base);
                }
                return;
            }
        } catch (InvalidProtocolBufferException e) {
            log.warn("bỏ sự kiện không giải mã được trên {}", subject);
            return;
        }
        String allowed = msg.getHeaders() == null ? null : msg.getHeaders().getFirst(NatsHeaders.AUDIENCE);
        if (live) {
            var recipients = new java.util.HashMap<String, Long>();
            try {
                for (String item : allowed.split(",")) {
                    int split = item.indexOf('=');
                    if (split < 0) recipients.put(item, -1L);
                    else recipients.put(item.substring(0, split), Long.parseLong(item.substring(split + 1)));
                }
            } catch (NumberFormatException malformed) {
                return;
            }
            for (Session s : f.sessions) s.live(id, base, recipients);
            return;
        }
        Set<String> audience = allowed == null ? null : Set.of(allowed.split(","));
        for (Session s : f.sessions) {
            if (subject.startsWith("user.")) {
                s.emit(base);
            } else {
                s.emitRoom(id, base, audience);
            }
        }
    }

    public void subscribeUser(Session s) {
        join(users, s.userId, Subjects.userOut(s.userId), s);
    }

    public void unsubscribeUser(Session s) {
        leave(users, s.userId, s);
    }

    public void subscribeRoom(long room, Session s) {
        join(rooms, room, Subjects.roomOut(room), s);
    }

    public void unsubscribeRoom(long room, Session s) {
        leave(rooms, room, s);
    }

    private void join(ConcurrentHashMap<Long, Fanout> map, long id, String subject, Session s) {
        map.compute(id, (k, f) -> {
            Fanout fan = f;
            if (fan == null) {
                bus.subscribe(Long.hashCode(id), subject);
                fan = new Fanout(subject);
            }
            fan.sessions.add(s);
            return fan;
        });
    }

    private void leave(ConcurrentHashMap<Long, Fanout> map, long id, Session s) {
        map.computeIfPresent(id, (k, f) -> {
            f.sessions.remove(s);
            if (f.sessions.isEmpty()) {
                bus.unsubscribe(Long.hashCode(id), f.subject);
                return null;
            }
            return f;
        });
    }

    public int userSubscriptions() {
        return users.size();
    }

    public int roomSubscriptions() {
        return rooms.size();
    }
}
