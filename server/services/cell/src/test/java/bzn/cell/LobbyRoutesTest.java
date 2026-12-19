package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.time.Clock;
import bzn.gateway.bus.NatsHeaders;
import bzn.gateway.bus.Subjects;
import bzn.journal.JournalSchema;
import bzn.protocol.client.v1alpha1.ChatAction;
import bzn.protocol.client.v1alpha1.ChatHistory;
import bzn.protocol.client.v1alpha1.ChatModeration;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.LobbyListRequest;
import bzn.protocol.client.v1alpha1.LobbyListResponse;
import bzn.protocol.client.v1alpha1.QuickSeatRequest;
import bzn.protocol.client.v1alpha1.QuickSeatResponse;
import bzn.protocol.client.v1alpha1.RoomAvailability;
import bzn.protocol.client.v1alpha1.RoomChatRequest;
import bzn.protocol.client.v1alpha1.SystemOp;
import bzn.protocol.client.v1alpha1.SeatAction;
import bzn.protocol.client.v1alpha1.SeatRequest;
import bzn.protocol.client.v1alpha1.SeatSnapshot;
import bzn.protocol.common.v1alpha1.ErrorCode;
import bzn.testkit.containers.BznContainers;
import io.nats.client.Connection;
import io.nats.client.Nats;
import io.nats.client.impl.Headers;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

class LobbyRoutesTest {
    @Test
    void moduleFilterRunsBeforeLimitAndNeverRevealsPrivateOrEmptyRooms() throws Exception {
        try (var pg = BznContainers.postgres(); var broker = BznContainers.nats()) {
            pg.start();
            broker.start();
            var ds = new PGSimpleDataSource();
            ds.setURL(pg.getJdbcUrl());
            ds.setUser(pg.getUsername());
            ds.setPassword(pg.getPassword());
            JournalSchema.migrate(ds);
            var bus = Nats.connect(BznContainers.natsUrl(broker));
            try (var c = ds.getConnection(); var sql = c.createStatement();
                 var lobby = new LobbyRoutes(bus, ds, Clock.system())) {
                bus.flush(Duration.ofSeconds(3));
                sql.execute("""
                        INSERT INTO node_lease(node_id,cell,expires_at) VALUES ('live','a',now()+interval '1 hour');
                        INSERT INTO room_head(room_id,owner_node,owner_epoch)
                          SELECT id,'live',1 FROM generate_series(1,155) id;
                        INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms)
                          SELECT room_id,CASE WHEN room_id%2=0 THEN 'spy' ELSE 'counter' END,1,'state',0,0
                          FROM room_head;
                        INSERT INTO room_seating(room_id,capacity,hold_ms) SELECT room_id,8,15000 FROM room_head;
                        INSERT INTO hosted_room(room_id,host_id,invite_only)
                          SELECT room_id,CASE WHEN room_id<>4 THEN 15 END,room_id=2 FROM room_head;
                        """);
                var full = scan(bus, "");
                assertThat(full.ids()).hasSize(154).doesNotContain(2L).contains(4L);
                assertThat(lobby.pageRequests()).isEqualTo(4);
                assertThat(lobby.pageQueries()).isEqualTo(4);
                var filtered = scan(bus, "spy");
                assertThat(filtered.ids()).containsExactlyElementsOf(
                        java.util.stream.LongStream.rangeClosed(3, 77).map(i -> 2 * i).boxed().toList());
                assertThat(lobby.pageRequests()).isEqualTo(6);
                assertThat(lobby.pageQueries()).isEqualTo(6);
                assertThat(filtered.bytes()).isLessThan(full.bytes());
                // Không dùng thời gian máy thử làm điều kiện đạt. Đảo thứ tự để so cùng dữ liệu.
                long[] allTimes = new long[5];
                long[] scopedTimes = new long[5];
                for (int i = 0; i < allTimes.length; ++i) {
                    for (int j = 0; j < 2; ++j) {
                        boolean scoped = (i + j) % 2 == 0;
                        long start = System.nanoTime();
                        var sample = scan(bus, scoped ? "spy" : "");
                        (scoped ? scopedTimes : allTimes)[i] = System.nanoTime() - start;
                        assertThat(sample).isEqualTo(scoped ? filtered : full);
                    }
                }
                java.util.Arrays.sort(allTimes);
                java.util.Arrays.sort(scopedTimes);
                System.out.println("LOBBY_BYTES all=" + full.bytes() + " scoped=" + filtered.bytes()
                        + " medianNanos=" + allTimes[2] + "/" + scopedTimes[2]);
                assertThat(list(bus, 0, "counter").getRoomsList()).allMatch(room -> room.getModuleId().equals("counter"));
                assertThat(list(bus, 0, "missing").getRoomsList()).isEmpty();
                assertThat(list(bus, 154, "spy").getRoomsList()).isEmpty();
                sql.execute("UPDATE hosted_room SET invite_only=true WHERE room_id=6");
                assertThat(list(bus, 0, "spy").getRooms(0).getRoomId()).isEqualTo(8);
                long before = lobby.pageQueries();
                for (String module : java.util.List.of("s py", "A", "x".repeat(64))) {
                    var query = LobbyListRequest.newBuilder().setPublicModuleId(module).build();
                    var frame = Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_LOBBY_LIST_VALUE)
                            .setBody(query.toByteString()).build();
                    var reply = request(bus, new Headers().add(NatsHeaders.USER, "15"), frame);
                    assertThat(reply.getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_INVALID_ARGUMENT);
                }
                assertThat(lobby.pageQueries()).isEqualTo(before);
            } finally {
                bus.close();
            }
        }
    }

    private record Scan(java.util.List<Long> ids, int bytes) {}

    private static Scan scan(Connection bus, String module) throws Exception {
        var ids = new java.util.ArrayList<Long>();
        int bytes = 0;
        long after = 0;
        do {
            var page = list(bus, after, module);
            bytes += page.getSerializedSize();
            for (var room : page.getRoomsList()) {
                assertThat(room.getRoomId()).isGreaterThan(after);
                if (!module.isEmpty()) {
                    assertThat(room.getModuleId()).isEqualTo(module);
                    assertThat(room.getOccupied()).isTrue();
                    assertThat(room.getHosted()).isTrue();
                }
                ids.add(room.getRoomId());
            }
            long next = page.getNextAfterRoomId();
            if (next != 0) {
                assertThat(page.getRoomsCount()).isEqualTo(50);
                assertThat(next).isGreaterThan(after).isEqualTo(ids.getLast());
            }
            after = next;
        } while (after != 0);
        return new Scan(ids, bytes);
    }

    @Test
    @SuppressWarnings("try")
    void pagesWithoutDuplicatesDistinguishesOwnersAndGuardsChat() throws Exception {
        try (var pg = BznContainers.postgres(); var broker = BznContainers.nats()) {
            pg.start();
            broker.start();
            var ds = new PGSimpleDataSource();
            ds.setURL(pg.getJdbcUrl());
            ds.setUser(pg.getUsername());
            ds.setPassword(pg.getPassword());
            JournalSchema.migrate(ds);
            var nats = Nats.connect(BznContainers.natsUrl(broker));
            try (var c = ds.getConnection(); var sql = c.createStatement();
                 var lobby = new LobbyRoutes(nats, ds, Clock.system())) {
                nats.flush(Duration.ofSeconds(3));
                sql.execute("""
                        INSERT INTO node_lease(node_id, cell, expires_at)
                        VALUES ('live', 'a', clock_timestamp()+interval '1 hour'),
                               ('gone', 'b', clock_timestamp()-interval '1 hour');
                        INSERT INTO room_head(room_id,owner_node,owner_epoch)
                        SELECT id, CASE WHEN id=2 THEN 'gone' ELSE 'live' END, 2 FROM generate_series(1,52) id;
                        INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms,accepting,notice)
                        SELECT room_id,'test',1,CASE WHEN room_id=5 THEN 'state' ELSE 'round' END,1,1000,
                               room_id<>3,CASE WHEN room_id=3 THEN 'Bảo trì' ELSE '' END FROM room_head;
                        INSERT INTO room_fault(room_id,owner_epoch,node_id,stage,detail)
                        VALUES (1,1,'live','draw','old'),(4,2,'live','draw','private');
                        """);
                sql.execute("UPDATE room_module SET fee_code='table-test' WHERE room_id=1");
                sql.execute("SELECT bzn_journal_append(1,2,0,gen_random_uuid(),12::smallint,decode('0200','hex'))");
                sql.execute("SELECT bzn_journal_append(1,2,1,gen_random_uuid(),12::smallint,decode('0300','hex'))");
                var page = list(nats, 0);
                for (int i = 0; i < 40 && page.getRooms(0).getCancelledRounds() == 0; i++) {
                    Thread.sleep(50);
                    page = list(nats, 0);
                }
                assertThat(page.getRooms(0).getCompletedRounds()).isOne();
                assertThat(page.getRooms(0).getCancelledRounds()).isOne();
                assertThat(page.getRooms(0).getFeeCode()).isEqualTo("table-test");
                assertThat(page.getRooms(0).getJackpotId()).isZero();
                assertThat(page.getRoomsCount()).isEqualTo(50);
                for (int i = 0; i < 50; i++) {
                    assertThat(page.getRooms(i).getRoomId()).isEqualTo(i + 1L);
                }
                assertThat(page.getRooms(0).getAvailability()).isEqualTo(RoomAvailability.ROOM_AVAILABILITY_ONLINE);
                assertThat(page.getRooms(1).getAvailability()).isEqualTo(RoomAvailability.ROOM_AVAILABILITY_OFFLINE);
                assertThat(page.getRooms(2).getAvailability()).isEqualTo(RoomAvailability.ROOM_AVAILABILITY_MAINTENANCE);
                assertThat(page.getRooms(2).getNotice()).isEqualTo("Bảo trì");
                assertThat(page.getRooms(3).getAvailability()).isEqualTo(RoomAvailability.ROOM_AVAILABILITY_FAULTED);
                assertThat(page.toString()).doesNotContain("private");
                assertThat(page.getNextAfterRoomId()).isEqualTo(50);
                var end = list(nats, page.getNextAfterRoomId());
                assertThat(end.getRoomsList()).extracting(r -> r.getRoomId()).containsExactly(51L, 52L);
                assertThat(end.getNextAfterRoomId()).isZero();
                assertThat(list(nats, 52).getRoomsList()).isEmpty();

                var headers = new Headers().add(NatsHeaders.USER, "15");
                var chat = Envelope.newBuilder().setRoom(3).setOp(SystemOp.SYSTEM_OP_ROOM_CHAT_VALUE)
                        .setBody(RoomChatRequest.newBuilder().setText("xin chào").build().toByteString()).build();
                assertThat(request(nats, headers, chat).getError().getCode())
                        .isEqualTo(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                headers.add(NatsHeaders.JOINED_ROOM, "3");
                assertThat(request(nats, headers, chat).getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_UNAVAILABLE);
                sql.execute("UPDATE room_module SET accepting=true,notice='' WHERE room_id=3");
                assertThat(request(nats, headers, chat).hasError()).isFalse();

                var history = Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_CHAT_HISTORY_VALUE).setRoom(3).build();
                var recent = ChatHistory.parseFrom(request(nats, headers, history).getBody());
                assertThat(recent.getMessagesCount()).isOne();
                assertThat(recent.getModerator()).isFalse();
                var admin = new Headers().add(NatsHeaders.USER, "17").add(NatsHeaders.JOINED_ROOM, "3");
                var mute = ChatModeration.newBuilder().setUserId(15).setDurationSeconds(60)
                        .setAction(ChatAction.CHAT_ACTION_MUTE).setReason("Gửi trùng");
                var cmd = Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_CHAT_MODERATE_VALUE).setRoom(3)
                        .setBody(mute.build().toByteString());
                sql.execute("INSERT INTO chat_moderator VALUES(0,17)");
                assertThat(request(nats, admin, cmd.build()).getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                sql.execute("INSERT INTO chat_moderator VALUES(3,17)");
                assertThat(request(nats, admin, cmd.build()).hasError()).isFalse();
                assertThat(ChatHistory.parseFrom(request(nats, headers, history).getBody()).getMuted()).isTrue();
                assertThat(request(nats, headers, chat).getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                var global = chat.toBuilder().clearRoom().setOp(SystemOp.SYSTEM_OP_LOBBY_CHAT_VALUE).build();
                sql.execute("DELETE FROM lobby_chat_clock");
                sql.execute("INSERT INTO chat_blocked_phrase VALUES('CHÀO')");
                assertThat(request(nats, headers, global).getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                sql.execute("DELETE FROM chat_blocked_phrase");
                assertThat(request(nats, headers, global).hasError()).isFalse();
                var remove = ChatModeration.newBuilder().setMessageId(recent.getMessages(0).getMessageId())
                        .setAction(ChatAction.CHAT_ACTION_REMOVE).setReason("Sai kênh").build();
                cmd.setBody(remove.toByteString()).clearRoom();
                assertThat(request(nats, admin, cmd.build()).getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_STALE_STATE);
                assertThat(request(nats, admin, cmd.setRoom(3).build()).hasError()).isFalse();
                assertThat(ChatHistory.parseFrom(request(nats, headers, history).getBody()).getMessagesList()).isEmpty();
                var release = mute.setAction(ChatAction.CHAT_ACTION_UNMUTE).clearDurationSeconds().build();
                assertThat(request(nats, admin, cmd.setBody(release.toByteString()).build()).hasError()).isFalse();
                assertThat(ChatHistory.parseFrom(request(nats, headers, history).getBody()).getMuted()).isFalse();
                try (var audit = sql.executeQuery("SELECT count(*) FROM chat_audit WHERE actor_id=17 AND room_id=3 AND user_id=15")) {
                    assertThat(audit.next()).isTrue();
                    assertThat(audit.getInt(1)).isEqualTo(3);
                }

                sql.execute("INSERT INTO room_seating(room_id,capacity,hold_ms) VALUES(3,2,30000)");
                assertThat(list(nats, 0).getRooms(2).getSeatCapacity()).isEqualTo(2);
                String seat = bzn.core.id.Uuid7Generator.system().next().toString();
                var visitor = new Headers().add(NatsHeaders.USER, "16").add(NatsHeaders.JOINED_ROOM, "3");
                var reserve = seats(SeatAction.SEAT_ACTION_RESERVE, seat, 1);
                var held = request(nats, headers, reserve);
                assertThat(held.hasError()).isFalse();
                assertThat(request(nats, headers, reserve).getBody()).isEqualTo(held.getBody());
                assertThat(request(nats, headers, seats(SeatAction.SEAT_ACTION_RESERVE, seat, 0)).getError().getCode())
                        .isEqualTo(ErrorCode.ERROR_CODE_DUPLICATE_ACTION_MISMATCH);
                var view = request(nats, visitor, seats(SeatAction.SEAT_ACTION_LIST, "", 0));
                var hidden = SeatSnapshot.parseFrom(view.getBody()).getOccupied(0);
                assertThat(hidden.getPosition()).isOne();
                assertThat(hidden.getReservationId()).isEmpty();
                assertThat(request(nats, visitor, seats(SeatAction.SEAT_ACTION_CONFIRM, seat, 1)).getError().getCode())
                        .isEqualTo(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                assertThat(request(nats, visitor, seats(SeatAction.SEAT_ACTION_RELEASE, seat, 1)).getError().getCode())
                        .isEqualTo(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                var fresh = seats(SeatAction.SEAT_ACTION_RESERVE, bzn.core.id.Uuid7Generator.system().next().toString(), 1);
                assertThat(request(nats, visitor, fresh).getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_STALE_STATE);
                sql.execute("UPDATE lobby_seat SET expires_ms=1 WHERE room_id=3");
                assertThat(request(nats, headers, seats(SeatAction.SEAT_ACTION_CONFIRM, seat, 1)).getError().getCode())
                        .isEqualTo(ErrorCode.ERROR_CODE_ACTION_EXPIRED);
                assertThat(request(nats, visitor, fresh).hasError()).isFalse();
                assertThat(request(nats, headers, reserve).getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_ACTION_EXPIRED);

                sql.execute("UPDATE room_module SET accepting=false WHERE room_id=3");
                sql.execute("INSERT INTO room_seating(room_id,capacity,hold_ms) VALUES(2,1,30000),(4,1,30000),(5,1,30000),(6,1,30000)");
                var group = list(nats, 0).getRooms(4).getSeatGroup();
                var quick = QuickSeatRequest.newBuilder().setGroup(group)
                        .setReservationId(bzn.core.id.Uuid7Generator.system().next().toString());
                var fast = Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_QUICK_SEAT_VALUE).setBody(quick.build().toByteString()).build();
                var fast2 = fast.toBuilder().setBody(quick.clone().setReservationId(
                        bzn.core.id.Uuid7Generator.system().next().toString()).build().toByteString()).build();
                try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                    var a = threads.submit(() -> QuickSeats.reserve(ds, fast, 15, 0));
                    var b = threads.submit(() -> QuickSeats.reserve(ds, fast2, 16, 0));
                    var one = a.get(5, TimeUnit.SECONDS);
                    var two = b.get(5, TimeUnit.SECONDS);
                    assertThat(java.util.List.of(QuickSeatResponse.parseFrom(one.getBody()).getRoomId(),
                            QuickSeatResponse.parseFrom(two.getBody()).getRoomId())).containsExactlyInAnyOrder(5L,6L);
                    assertThat(request(nats, headers, fast).getBody()).isEqualTo(one.getBody());
                    assertThat(request(nats, visitor, fast).getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                    var changed = fast.toBuilder().setBody(quick.setGroup(group.toBuilder().setStake(1)).build().toByteString()).build();
                    assertThat(request(nats, headers, changed).getError().getCode())
                            .isEqualTo(ErrorCode.ERROR_CODE_DUPLICATE_ACTION_MISMATCH);
                    var full = fast.toBuilder().setBody(quick.setGroup(group)
                            .setReservationId(bzn.core.id.Uuid7Generator.system().next().toString()).build().toByteString()).build();
                    assertThat(request(nats, admin, full).getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_UNAVAILABLE);
                }
                var store = new bzn.journal.JdbcJournalStore(ds);
                assertThat(store.access(5, 15, 0).permitted()).isTrue();
                sql.execute("SELECT bzn_control_player(15,'SUSPEND','Thử chặn')");
                assertThat(store.access(5, 15, 0).permitted()).isFalse();
                assertThat(request(nats, headers, global).getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                assertThat(request(nats, headers, fast).getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                assertThat(request(nats, headers, seats(SeatAction.SEAT_ACTION_LIST, "", 0)).getError().getCode())
                        .isEqualTo(ErrorCode.ERROR_CODE_PERMISSION_DENIED);
                sql.execute("SELECT bzn_control_player(15,'RESTORE','Mở lại')");
                assertThat(store.access(5, 15, 0).permitted()).isFalse();
                assertThat(store.access(5, 15, System.currentTimeMillis()+2000).permitted()).isTrue();
                assertThat(store.access(5, 16, 0).permitted()).isTrue();
                sql.execute("SELECT bzn_control_player(16,'REVOKE','Thu hồi')");
                assertThat(store.access(5, 16, 0).permitted()).isFalse();
                sql.execute("SELECT bzn_control_room(5,'DRAIN','Đang nghỉ','Thử ngừng')");
                assertThat(store.access(5, 17, 0).accepting()).isFalse();
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> sql.execute(
                        "SELECT bzn_control_room(5,'CLOSE','','Còn chủ')")).isInstanceOf(java.sql.SQLException.class);
                sql.execute("UPDATE room_head SET owner_node=NULL WHERE room_id=5");
                sql.execute("SELECT bzn_control_room(5,'CLOSE','','Đã dừng')");
                sql.execute("SELECT bzn_control_room(5,'OPEN','','Khôi phục')");
                sql.execute("UPDATE room_head SET owner_node='live' WHERE room_id=5");
                try (var ops = sql.executeQuery("SELECT count(*) FROM engine_control_audit")) {
                    assertThat(ops.next()).isTrue();
                    assertThat(ops.getInt(1)).isEqualTo(6);
                }

                sql.execute("INSERT INTO dr_admission(reduced_bets_per_second) VALUES(1)");
                var blocked = list(nats, 0);
                assertThat(blocked.getRooms(0).getAvailability()).isEqualTo(RoomAvailability.ROOM_AVAILABILITY_MAINTENANCE);
                assertThat(blocked.getRooms(4).getAvailability()).isEqualTo(RoomAvailability.ROOM_AVAILABILITY_ONLINE);
                sql.execute("""
                        UPDATE dr_admission SET approved=true, observed_at=clock_timestamp(),
                          replayed_at=clock_timestamp()-interval '8 seconds',
                          replayed_timeline=(SELECT timeline_id FROM pg_control_checkpoint())
                        """);
                assertThat(list(nats, 0).getRooms(0).getAvailability()).isEqualTo(RoomAvailability.ROOM_AVAILABILITY_LIMITED);
            } finally {
                nats.close();
            }
        }
    }

    @Test
    @SuppressWarnings("try")
    void blockedLobbyChatDoesNotBlockRoomChatCatalogOrSeatsAndHistoryStaysOrdered() throws Exception {
        try (var pg = BznContainers.postgres(); var broker = BznContainers.nats()) {
            pg.start();
            broker.start();
            var ds = new PGSimpleDataSource();
            ds.setURL(pg.getJdbcUrl());
            ds.setUser(pg.getUsername());
            ds.setPassword(pg.getPassword());
            JournalSchema.migrate(ds);
            var bus = Nats.connect(BznContainers.natsUrl(broker));
            try (var c = ds.getConnection(); var sql = c.createStatement();
                 var lobby = new LobbyRoutes(bus, ds, Clock.system())) {
                bus.flush(Duration.ofSeconds(3));
                sql.execute("""
                        INSERT INTO node_lease(node_id,cell,expires_at) VALUES ('live','a',now()+interval '1 hour');
                        INSERT INTO room_head(room_id,owner_node,owner_epoch) VALUES (3,'live',1),(4,'live',1);
                        INSERT INTO room_module(room_id,module_id,rules_version,archetype,game_id,betting_ms,accepting)
                        VALUES (3,'test',1,'state',1,1000,true),(4,'test',1,'state',1,1000,true);
                        INSERT INTO room_seating(room_id,capacity,hold_ms) VALUES (3,2,30000),(4,2,30000);
                        """);
                c.setAutoCommit(false);
                sql.execute("SELECT pg_advisory_xact_lock(hashtextextended('chat:0',0))");
                var headers = new Headers().add(NatsHeaders.USER, "15");
                var text = RoomChatRequest.newBuilder().setText("xin chào").build();
                var chat = Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_LOBBY_CHAT_VALUE)
                        .setBody(text.toByteString()).build();
                var sent = bus.requestWithTimeout(Subjects.LOBBY, headers, chat.toByteArray(), Duration.ofSeconds(4));
                awaitBlocked(sql);
                var history = Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_CHAT_HISTORY_VALUE).build();
                var read = bus.requestWithTimeout(Subjects.LOBBY, headers, history.toByteArray(), Duration.ofSeconds(4));
                var member = new Headers().add(NatsHeaders.USER, "16").add(NatsHeaders.JOINED_ROOM, "3");
                var local = chat.toBuilder().setRoom(3).setOp(SystemOp.SYSTEM_OP_ROOM_CHAT_VALUE).build();
                assertThat(request(bus, member, local).hasError()).isFalse();
                assertThat(list(bus, 0).getRoomsCount()).isEqualTo(2);
                String seat = bzn.core.id.Uuid7Generator.system().next().toString();
                var reservation = request(bus, member, seats(SeatAction.SEAT_ACTION_RESERVE, seat, 1));
                assertThat(reservation.hasError()).isFalse();
                assertThat(SeatSnapshot.parseFrom(reservation.getBody()).getOccupied(0).getReservationId()).isEqualTo(seat);
                assertThat(sent.isDone()).isFalse();
                assertThat(read.isDone()).isFalse();
                c.rollback();
                assertThat(Envelope.parseFrom(sent.get(3, TimeUnit.SECONDS).getData()).hasError()).isFalse();
                var reply = Envelope.parseFrom(read.get(3, TimeUnit.SECONDS).getData());
                assertThat(ChatHistory.parseFrom(reply.getBody()).getMessages(0).getText()).isEqualTo(text.getText());

                // Khóa kéo dài phải nhả luồng xử lý. Lệnh đã báo lỗi không được phát tin muộn.
                sql.execute("SELECT pg_advisory_xact_lock(hashtextextended('chat:0',0))");
                var blocked = bus.requestWithTimeout(Subjects.LOBBY, headers, chat.toByteArray(), Duration.ofSeconds(4));
                var queued = bus.requestWithTimeout(Subjects.LOBBY, headers, chat.toByteArray(), Duration.ofSeconds(4));
                for (var future : java.util.List.of(blocked, queued)) {
                    var result = Envelope.parseFrom(future.get(3, TimeUnit.SECONDS).getData());
                    assertThat(result.getError().getCode()).isEqualTo(ErrorCode.ERROR_CODE_UNAVAILABLE);
                }
                c.rollback();
                assertThat(ChatHistory.parseFrom(request(bus, headers, history).getBody()).getMessagesCount()).isOne();

                // Chờ một hàng ghế không chiếm hết luồng đặt phòng khác.
                sql.execute("SELECT FROM room_seating WHERE room_id=3 FOR UPDATE");
                var lookup = seats(SeatAction.SEAT_ACTION_LIST, "", 0);
                var delayed = bus.requestWithTimeout(Subjects.LOBBY, member, lookup.toByteArray(), Duration.ofSeconds(4));
                awaitBlocked(sql);
                var other = new Headers().add(NatsHeaders.USER, "17").add(NatsHeaders.JOINED_ROOM, "4");
                var key = bzn.core.id.Uuid7Generator.system().next().toString();
                var next = seats(SeatAction.SEAT_ACTION_RESERVE, key, 1).toBuilder().setRoom(4).build();
                assertThat(request(bus, other, next).hasError()).isFalse();
                assertThat(delayed.isDone()).isFalse();
                c.rollback();
                assertThat(Envelope.parseFrom(delayed.get(3, TimeUnit.SECONDS).getData()).hasError()).isFalse();
            } finally {
                bus.close();
            }
        }
    }

    private static void awaitBlocked(java.sql.Statement sql) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (true) {
            sql.execute("SELECT pg_stat_clear_snapshot()");
            try (var r = sql.executeQuery("""
                    SELECT FROM pg_stat_activity WHERE pg_backend_pid()=ANY(pg_blocking_pids(pid))
                    """)) {
                if (r.next()) break;
            }
            if (System.nanoTime() >= until) throw new AssertionError("Chưa thấy yêu cầu chờ khóa");
            Thread.sleep(10);
        }
    }

    private static Envelope seats(SeatAction action, String key, int position) {
        var request = SeatRequest.newBuilder().setAction(action).setPosition(position).setReservationId(key).build();
        return Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_ROOM_SEATS_VALUE).setRoom(3)
                .setBody(request.toByteString()).build();
    }

    private static LobbyListResponse list(Connection nats, long after) throws Exception {
        return list(nats, after, "");
    }

    private static LobbyListResponse list(Connection nats, long after, String module) throws Exception {
        var body = LobbyListRequest.newBuilder().setAfterRoomId(after).setPublicModuleId(module).build();
        var frame = Envelope.newBuilder().setOp(SystemOp.SYSTEM_OP_LOBBY_LIST_VALUE).setBody(body.toByteString()).build();
        var reply = request(nats, new Headers().add(NatsHeaders.USER, "15"), frame);
        assertThat(reply.hasError()).isFalse();
        return LobbyListResponse.parseFrom(reply.getBody());
    }

    private static Envelope request(Connection nats, Headers headers, Envelope frame) throws Exception {
        var result = nats.requestWithTimeout(Subjects.LOBBY, headers, frame.toByteArray(), Duration.ofSeconds(3))
                .get(4, TimeUnit.SECONDS);
        return Envelope.parseFrom(result.getData());
    }
}
