package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.gateway.bus.NatsHeaders;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.RoomControl;
import bzn.protocol.client.v1alpha1.RoomView;
import bzn.protocol.client.v1alpha1.SystemOp;
import io.nats.client.impl.Headers;
import io.nats.client.impl.NatsMessage;

/** Gửi khung đã xác thực tới bộ xử lý phòng, giữ nguyên mã thành viên khi thử lại. */
final class RoomControlFixture {
    private RoomControlFixture() {}

    static RoomView send(HostedRooms rooms, long user, long id, String member, RoomControl command)
            throws Exception {
        var response = request(rooms, user, id, member, command);
        assertThat(response.hasError()).as(response.getError().toString()).isFalse();
        return RoomView.parseFrom(response.getBody());
    }

    static Envelope request(HostedRooms rooms, long user, long id, String member, RoomControl command)
            throws Exception {
        var headers = new Headers();
        headers.add(NatsHeaders.USER, Long.toString(user));
        if (member != null) {
            headers.add(NatsHeaders.JOINED_ROOM, Long.toString(id));
            headers.add(NatsHeaders.MEMBERSHIP, member);
        }
        var message = NatsMessage.builder().subject("test.entry").headers(headers).data(new byte[0]).build();
        var frame = Envelope.newBuilder().setRoom(id).setOp(SystemOp.SYSTEM_OP_ROOM_CONTROL_VALUE)
                .setBody(command.toByteString()).build();
        return rooms.handle(message, frame, user);
    }
}
