package bzn.identity;

import bzn.core.time.Clock;
import bzn.identity.NotificationInbox.Kind;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.InboxChanged;
import bzn.protocol.client.v1alpha1.RoomInvitation;
import bzn.protocol.client.v1alpha1.RoomMembership;
import bzn.protocol.client.v1alpha1.SystemOp;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import java.time.Duration;
import java.util.concurrent.TimeoutException;

/** Tách kênh đánh thức trình duyệt khỏi giao dịch tài khoản và vòng lặp phòng. */
final class NotificationRelay implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(NotificationRelay.class.getName());
    private final IdentityStore store;
    private final NotificationInbox inbox;
    private final Connection bus;
    private final Dispatcher dispatcher;
    private final Clock clock;

    NotificationRelay(IdentityStore store, NotificationInbox inbox, Connection bus, Clock clock) {
        this.store = store;
        this.inbox = inbox;
        this.bus = bus;
        this.clock = clock;
        dispatcher = bus.createDispatcher(this::receive);
        dispatcher.setPendingLimits(4096, 8 * 1024 * 1024);
        dispatcher.subscribe("user.*.out", "player-inbox");
    }

    private void receive(Message message) {
        try {
            var env = Envelope.parseFrom(message.getData());
            int op = env.getOp();
            if (op != SystemOp.SYSTEM_OP_ROOM_INVITED_VALUE && op != SystemOp.SYSTEM_OP_ROOM_REMOVED_VALUE) return;
            String subject = message.getSubject();
            long owner = Long.parseLong(subject, 5, subject.length() - 4, 10);
            long now = clock.millis();
            if (op == SystemOp.SYSTEM_OP_ROOM_INVITED_VALUE) {
                var invite = RoomInvitation.parseFrom(env.getBody());
                if (invite.getRoomId() != env.getRoom() || invite.getInvitationId().isBlank()) return;
                inbox.room(owner, Kind.INVITE, invite.getInvitationId(), env.getRoom(), invite.getExpiresMs());
            } else {
                var member = RoomMembership.parseFrom(env.getBody());
                if (member.getMembershipId().isBlank()) return;
                Kind kind = switch (member.getReason()) {
                    case "KICK", "SCHEDULED" -> Kind.KICK;
                    case "IDLE" -> Kind.IDLE;
                    default -> null;
                };
                if (kind != null) inbox.room(owner, kind, member.getMembershipId(), env.getRoom(), now + 60_000);
            }
        } catch (InvalidProtocolBufferException | IllegalArgumentException | IllegalStateException failure) {
            LOG.log(System.Logger.Level.WARNING, "Chưa lưu được sự kiện phòng vào hộp thư");
        }
    }

    void publish() {
        if (bus.getStatus() != Connection.Status.CONNECTED) return;
        try {
            store.inTransaction(c -> {
                try (var q = c.prepareStatement("""
                        DELETE FROM notification_outbox WHERE user_id IN (
                            SELECT user_id FROM notification_outbox ORDER BY queued_at LIMIT 128 FOR UPDATE SKIP LOCKED)
                        RETURNING user_id,alert_id
                        """); var rows = q.executeQuery()) {
                    boolean sent = false;
                    while (rows.next()) {
                        var body = InboxChanged.newBuilder().setAlertId(rows.getLong(2)).build();
                        var frame = Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_INBOX_CHANGED_VALUE)
                                .setBody(body.toByteString()).build();
                        bus.publish("user." + rows.getLong(1) + ".out", frame.toByteArray());
                        sent = true;
                    }
                    if (sent) bus.flush(Duration.ofMillis(500));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                } catch (TimeoutException timeout) {
                    throw new IllegalStateException(timeout);
                }
                return null;
            });
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "Sẽ thử lại đồng bộ hộp thư");
        }
    }

    @Override public void close() {
        bus.closeDispatcher(dispatcher);
    }
}
