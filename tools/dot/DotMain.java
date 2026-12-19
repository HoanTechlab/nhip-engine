package bzn.gateway.dev;

import static bzn.protocol.client.v1alpha1.SystemOp.*;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.gateway.Gateway;
import bzn.gateway.GatewayConfig;
import bzn.gateway.support.TestClient;
import bzn.gateway.support.TestKeys;
import bzn.protocol.client.v1alpha1.*;
import com.google.protobuf.ByteString;
import io.nats.client.Nats;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;

/** Chỉ phục vụ dữ liệu thử. Kênh điều khiển là hai ống của tiến trình cha, không có cổng quản trị. */
public final class DotMain {
    private static final Uuid7Generator IDS = Uuid7Generator.system();
    private static final TestKeys KEYS = new TestKeys("dot-local");

    private static Gateway gateway(String name, String url) throws Exception {
        var b = GatewayConfig.builder(url, KEYS.publicJwks());
        b.bindHost = "127.0.0.1";
        b.port = 0;
        b.gatewayId = "dot-" + name;
        b.heartbeatMs = 2000;
        b.idleTimeoutMs = 10000;
        b.requestTimeoutMs = 4000;
        b.resumeRetentionMs = 60000;
        b.drainWaitMs = 2000;
        return Gateway.start(b.build(), Clock.system());
    }

    private static void report(String value) {
        System.out.println("BZN_DOT " + value);
        System.out.flush();
    }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Exception e) {
            e.printStackTrace(System.err);
            System.exit(1);
        }
        System.exit(0);
    }

    private static void run(String[] args) throws Exception {
        var input = new BufferedReader(new InputStreamReader(System.in));
        String nats = "nats://dot:" + input.readLine() + "@127.0.0.1:" + Integer.parseInt(args[0]);
        String jdbc = "jdbc:postgresql://127.0.0.1:" + Integer.parseInt(args[1]) + "/postgres";
        try (var nc = Nats.connect(nats); var environment = new RoundFixture()) {
            environment.start(nc, jdbc, "dot", input.readLine(), false, 3, 0, 1, 1);
            try (var a = gateway("a", nats); var b = gateway("b", nats)) {
                if ("test".equals(args[2])) {
                    checkDemo(environment, a.port(), b.port());
                    return;
                }
                report("READY " + a.port() + " " + b.port());
                for (String request; (request = input.readLine()) != null;) {
                    switch (request) {
                        case "21", "22" -> report("TOKEN " + KEYS.token(Long.parseLong(request), 600_000));
                        case "HEALTH" -> report(nc.getStatus() == io.nats.client.Connection.Status.CONNECTED
                                && a.port() > 0 && b.port() > 0 ? "OK" : "OFFLINE");
                        case "STOP" -> { return; }
                        default -> report("INVALID");
                    }
                }
            }
        }
    }

    private static ByteString call(TestClient client, int op, long room, ByteString body) {
        var r = client.call(op, room, body);
        if (r.hasError()) throw new IllegalStateException("Op " + op + " " + r.getError().getCode());
        return r.getBody();
    }

    private static TableView table(TestClient client, long id, TableRequest.Builder request) throws Exception {
        return TableView.parseFrom(call(client, SYSTEM_OP_TABLE_VALUE, id, request.build().toByteString()));
    }

    private static TableView view(TestClient c, long room) throws Exception {
        return table(c, room, TableRequest.newBuilder().setActionValue(1));
    }

    private static void enter(TestClient client, int seat, LobbyRoom room) throws Exception {
        long id = room.getRoomId();
        var reservation = IDS.next().toString();
        var req = QuickSeatRequest.newBuilder().setGroup(room.getSeatGroup()).setReservationId(reservation)
                .build().toByteString();
        var response = call(client, SYSTEM_OP_QUICK_SEAT_VALUE, 0, req);
        var held = QuickSeatResponse.parseFrom(response);
        if (held.getRoomId() != id || held.getSeat().getPosition() != seat || held.getSeat().getConfirmed()
                || !reservation.equals(held.getSeat().getReservationId()) || vin(client) != 1000
                || !call(client, SYSTEM_OP_QUICK_SEAT_VALUE, 0, req).equals(response)) {
            throw new IllegalStateException("Giữ ghế sai hoặc trừ tiền sớm");
        }
        call(client, SYSTEM_OP_ROOM_JOIN_VALUE, id, ByteString.EMPTY);
        var terms = view(client, id);
        var buy = TableRequest.newBuilder().setActionValue(2).setActionId(IDS.next().toString())
                .setReservationId(reservation).setBuyIn(terms.getBuyIn()).setCurrency(terms.getCurrency())
                .setStake(terms.getStake()).setFee(terms.getFee());
        table(client, id, buy);
        table(client, id, buy);
    }

    private static TableView phase(TestClient client, long room, TablePhase expected) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(16);
        do {
            var state = view(client, room);
            if (state.getPhase() == expected) return state;
            Thread.sleep(90);
        } while (System.nanoTime() < end);
        throw new IllegalStateException("Bàn chưa đến " + expected);
    }

    private static void pick(TestClient c, long id, TableView t, int choice) throws Exception {
        table(c, id, TableRequest.newBuilder().setActionValue(3).setActionId(IDS.next().toString())
                .setReservationId(t.getReservationId()).setHand(t.getHand()).setChoice(choice));
    }

    private static long vin(TestClient client) throws Exception {
        return BalancesGetResponse.parseFrom(call(client, WalletOp.WALLET_OP_BALANCES_GET_VALUE, 0, ByteString.EMPTY))
                .getBalancesList().stream().filter(b -> b.getCurrencyValue() == 1).findFirst().orElseThrow().getAmount();
    }

    private static void checkDemo(RoundFixture fixture, int portA, int portB) throws Exception {
        try (var a = TestClient.connect(portA); var b = TestClient.connect(portB)) {
            if (a.login(KEYS.token(21, 60_000)).getUserId() != 21 || b.login(KEYS.token(22, 60_000)).getUserId() != 22
                    || vin(a) != 1000 || vin(b) != 1000) throw new IllegalStateException("Sai dữ liệu đầu vào");
            var lobby = LobbyListResponse.parseFrom(call(a, SYSTEM_OP_LOBBY_LIST_VALUE, 0, ByteString.EMPTY));
            if (lobby.getRoomsCount() != 4) throw new IllegalStateException("Thiếu phòng");
            call(b, SYSTEM_OP_LOBBY_LIST_VALUE, 0, ByteString.EMPTY);
            var room = lobby.getRoomsList().stream().filter(r -> "table".equals(r.getArchetype())).findFirst().orElseThrow();
            long id = room.getRoomId();
            var hello = RoomChatRequest.newBuilder().setText("Chào sảnh").build().toByteString();
            call(b, SYSTEM_OP_LOBBY_CHAT_VALUE, 0, hello);
            var history = ChatHistory.parseFrom(call(a, SYSTEM_OP_CHAT_HISTORY_VALUE, 0, ByteString.EMPTY));
            if (!history.getModerator() || history.getMessagesCount() != 1 || history.getMessages(0).getUserId() != 22
                    || !b.call(SYSTEM_OP_CHAT_HISTORY_VALUE, id, ByteString.EMPTY).hasError()) {
                throw new IllegalStateException("Sai lịch sử hoặc quyền kênh");
            }
            var remove = ChatModeration.newBuilder().setAction(ChatAction.CHAT_ACTION_REMOVE)
                    .setMessageId(history.getMessages(0).getMessageId()).setReason("Kiểm tra").build().toByteString();
            if (!b.call(SYSTEM_OP_CHAT_MODERATE_VALUE, 0, remove).hasError()) throw new IllegalStateException("Sai quyền");
            call(a, SYSTEM_OP_CHAT_MODERATE_VALUE, 0, remove);
            if (ChatHistory.parseFrom(call(b, SYSTEM_OP_CHAT_HISTORY_VALUE, 0, ByteString.EMPTY)).getMessagesCount() != 0)
                throw new IllegalStateException("Còn tin đã thu hồi");
            enter(a, 0, room);
            call(a, SYSTEM_OP_ROOM_CHAT_VALUE, id, RoomChatRequest.newBuilder().setText("Chào bàn").build().toByteString());
            enter(b, 1, room);
            if (ChatHistory.parseFrom(call(b, SYSTEM_OP_CHAT_HISTORY_VALUE, id, ByteString.EMPTY)).getMessagesCount() != 1)
                throw new IllegalStateException("Thiếu tin phòng");
            var first = phase(a, id, TablePhase.TABLE_PHASE_PLAYING);
            pick(a, id, first, 2);
            var second = view(b, id);
            if (second.getMyChoice() != 0 || second.getHand() != first.getHand()) {
                throw new IllegalStateException("Sai trạng thái riêng");
            }
            pick(b, id, second, 1);
            if (phase(a, id, TablePhase.TABLE_PHASE_CLOSED).getReturned() != 29
                    || phase(b, id, TablePhase.TABLE_PHASE_CLOSED).getReturned() != 10
                    || vin(a) != 1009 || vin(b) != 990) throw new IllegalStateException("Sai số dư");
            var page = WalletHistory.parseFrom(call(a, WalletOp.WALLET_OP_HISTORY_VALUE, 0,
                    WalletHistoryRequest.newBuilder().setCurrencyValue(1).build().toByteString()));
            if (page.getEntriesList().stream().noneMatch(line -> line.getAmount() == 29)) {
                throw new IllegalStateException("Thiếu bút toán trả tiền");
            }
            String ledger = fixture.tableLedger().strip();
            if (!ledger.equals("{\"hands\":1,\"fees\":1,\"discrepancies\":0,\"pending\":0,\"imbalances\":0,\"escrow\":0}")) {
                throw new IllegalStateException("Sai đối soát " + ledger);
            }
            report("PASS rooms=4 VIN21=1009 VIN22=990 " + ledger);
        }
    }
}
