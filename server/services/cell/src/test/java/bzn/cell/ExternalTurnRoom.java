package bzn.cell;

import static bzn.protocol.client.v1alpha1.RoomOperation.*;
import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.id.Uuid7Generator;
import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.RoomChatRequest;
import bzn.protocol.client.v1alpha1.RoomControl;
import bzn.protocol.client.v1alpha1.RoomOperation;
import bzn.protocol.client.v1alpha1.RoomEntry;
import bzn.protocol.client.v1alpha1.RoomRole;
import bzn.protocol.client.v1alpha1.RoomView;
import bzn.protocol.client.v1alpha1.StateCommand;
import bzn.protocol.client.v1alpha1.SystemOp;
import com.google.protobuf.ByteString;
import io.nats.client.Connection;
import io.nats.client.impl.Headers;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** Gửi hợp đồng nội bộ như cổng đã xác thực, đến đúng tiến trình cài từ gói SDK. */
final class ExternalTurnRoom {
    private static final long ROOM = 14;
    private final Connection bus;
    private final Headers headers = new Headers();

    private ExternalTurnRoom(Connection bus, long user) {
        this.bus = bus;
        headers.add(NatsHeaders.USER, Long.toString(user));
    }

    static void verify(Connection bus) throws Exception {
        var host = new ExternalTurnRoom(bus, 31);
        var guest = new ExternalTurnRoom(bus, 32);
        var opened = host.join(open("An").setInviteOnly(true));
        assertThat(opened.getProfile().getMinimumPlayers()).isEqualTo(2);
        assertThat(opened.getProfile().getRulesVersion()).isEqualTo(2);
        assertThat(opened.getMembers(0).getSeated()).isTrue();
        assertThat(opened.getMembers(0).getReady()).isTrue();
        assertThat(opened.getWallet()).isFalse();
        var invite = host.control(op(ROOM_OPERATION_INVITE).setTarget(32).setRole(RoomRole.ROOM_ROLE_PLAYER))
                .getInvitation();
        guest.join(open("Bình").setInvitationId(invite.getInvitationId()));
        guest.request(ROOM, SystemOp.SYSTEM_OP_ROOM_CHAT_VALUE, RoomChatRequest.newBuilder()
                .setText("Bắt đầu nhé").build().toByteString());
        var ready = guest.control(op(ROOM_OPERATION_READY));
        assertThat(ready.getStartDeadlineMs()).isPositive();
        var first = host.control(op(ROOM_OPERATION_START).setMatch(opened.getLastMatch())).getCurrent();
        assertThat(first.getModuleId()).isEqualTo("word-chain");
        assertThat(first.getTurnPlayer()).isEqualTo(31L);
        assertThat(first.getTurn()).isOne();
        var command = op(ROOM_OPERATION_PLAY).setMatch(first.getMatch()).setPlay(StateCommand.newBuilder()
                .setActionId(Uuid7Generator.system().next().toString()).setTurn(first.getTurn())
                .setExpectedVersion(first.getVersion()).setCommand(1).setPayload(ByteString.copyFromUtf8("CÂY XANH")));
        var accepted = host.control(command);
        var retried = host.control(command);
        assertThat(accepted.hasReceipt()).isTrue();
        assertThat(retried.getReceipt()).isEqualTo(accepted.getReceipt());
        var next = guest.control(op(ROOM_OPERATION_VIEW)).getCurrent();
        assertThat(next.getVersion()).isOne();
        assertThat(next.getTurn()).isEqualTo(2L);
        assertThat(next.getTurnPlayer()).isEqualTo(32L);
        assertThat(next.getPublicState().toStringUtf8()).isEqualTo("cây xanh");
    }

    private static RoomControl.Builder open(String name) {
        return op(ROOM_OPERATION_OPEN).setRole(RoomRole.ROOM_ROLE_PLAYER).setNickname(name)
                .setEntry(RoomEntry.newBuilder().setModuleId("word-chain").setRulesVersion(2)
                        .setFirstRoom(ROOM).setRoomCount(1).setRequestId(Uuid7Generator.system().next().toString()));
    }

    private static RoomControl.Builder op(RoomOperation op) {
        return RoomControl.newBuilder().setOperation(op);
    }

    private RoomView join(RoomControl.Builder command) throws Exception {
        var view = control(command);
        assertThat(view.getMembershipId()).isNotBlank();
        headers.add(NatsHeaders.JOINED_ROOM, Long.toString(ROOM));
        headers.add(NatsHeaders.MEMBERSHIP, view.getMembershipId());
        return view;
    }

    private RoomView control(RoomControl.Builder command) throws Exception {
        long id = command.hasEntry() && command.getInviteOnly() ? 0 : ROOM;
        return RoomView.parseFrom(request(id, SystemOp.SYSTEM_OP_ROOM_CONTROL_VALUE, command.build().toByteString()));
    }

    private ByteString request(long id, int operation, ByteString body) throws Exception {
        var frame = Envelope.newBuilder().setRoom(id).setOp(operation).setBody(body).build();
        var result = bus.requestWithTimeout(Subjects.LOBBY, headers, frame.toByteArray(), Duration.ofSeconds(4))
                .get(5, TimeUnit.SECONDS);
        var response = Envelope.parseFrom(result.getData());
        assertThat(response.hasError()).as(response.getError().toString()).isFalse();
        return response.getBody();
    }
}
