package bzn.wallet.pg;

import static bzn.wallet.pg.TableEscrow.Phase.ACTIVE;
import static bzn.wallet.pg.TableEscrow.Phase.CLOSED;
import static bzn.wallet.pg.TableEscrow.Phase.DECLINED;
import static bzn.wallet.pg.TableEscrow.Phase.FUNDING;
import static bzn.wallet.pg.TableEscrow.Phase.RETURNING;
import static bzn.wallet.pg.WalletTransfers.Stage.COMPLETED;
import static bzn.wallet.pg.WalletTransfers.Stage.IN_TRANSIT;
import static bzn.wallet.pg.WalletTransfers.Stage.REJECTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.core.id.Uuid7Generator;
import bzn.core.time.Clock;
import bzn.testkit.containers.BznContainers;
import bzn.wallet.api.AccountIds;
import java.sql.SQLException;
import java.sql.SQLTransientException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

class TableEscrowTest {
    private static final PostgreSQLContainer PG = BznContainers.postgres();
    private static final Uuid7Generator IDS = Uuid7Generator.system();
    private static WalletDb db;

    @BeforeAll
    static void init() throws SQLException {
        PG.start();
        db = new WalletDb(PG).migrate();
        db.openPlayers(20, 28, 1, 100);
        db.openPlayers(20, 28, 2, 50);
    }

    @AfterAll
    static void end() {
        PG.stop();
    }

    private static PgWalletService owner(String node, int... parts) throws SQLException {
        return new PgWalletService(db.ds, PgWalletService.Config.defaults(node).withLanes(1)
                .withPartitions(parts).withTiming(0, 0, 0), Clock.system(), null).start();
    }

    private static void audit() throws SQLException {
        assertThat(db.violations()).isEmpty();
        assertThat(db.count("SELECT count(*) FROM wallet_transfer_audit WHERE clearing<>in_transit")).isZero();
    }

    @Test
    void twoTablesCannotBuyInTwiceForEightyAndStaleSeatCannotSpendNewMoney() throws Exception {
        try (var player = owner("players", 20, 21); var left = owner("left", 110);
             var right = owner("right", 111); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = new TableEscrow(left);
            var b = new TableEscrow(right);
            UUID first = IDS.next();
            UUID second = IDS.next();
            assertThat(a.buyIn(first, 110, 0, 20, 1, 80).phase()).isEqualTo(FUNDING);
            assertThat(a.buyIn(first, 110, 0, 20, 1, 80).phase()).isEqualTo(FUNDING);
            assertThatThrownBy(() -> a.buyIn(first, 110, 0, 20, 1, 79)).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> a.buyIn(IDS.next(), 110, 0, 21, 1, 10)).isInstanceOf(SQLException.class);
            assertThat(b.buyIn(second, 111, 1, 20, 1, 80).phase()).isEqualTo(FUNDING);
            var u = new WalletTransfers(player);
            var x = pool.submit(() -> u.advance(first));
            var y = pool.submit(() -> u.advance(second));
            assertThat(List.of(x.get(), y.get())).containsExactlyInAnyOrder(IN_TRANSIT, REJECTED);
            boolean won = x.get() == IN_TRANSIT;
            UUID id = won ? first : second;
            var winning = won ? a : b;
            var losing = won ? b : a;
            var t = new WalletTransfers(won ? left : right);
            assertThat(losing.seat(won ? second : first).phase()).isEqualTo(DECLINED);
            assertThat(db.balance(20, 1)).containsExactly(20, 0);
            assertThat(winning.seat(id).phase()).isEqualTo(FUNDING);
            assertThat(t.advance(id)).isEqualTo(COMPLETED);
            var seat = winning.seat(id);
            assertThat(seat.phase()).isEqualTo(ACTIVE);
            assertThat(seat.balance()).isEqualTo(80);
            assertThatThrownBy(() -> winning.cashOut(IDS.next(), seat.table(), id, 21)).isInstanceOf(SQLException.class);
            UUID exit = IDS.next();
            assertThat(winning.cashOut(exit, seat.table(), id, 20).phase()).isEqualTo(RETURNING);
            assertThat(t.advance(exit)).isEqualTo(IN_TRANSIT);
            assertThat(winning.cashOut(exit, seat.table(), id, 20).phase()).isEqualTo(RETURNING);
            assertThat(db.balance(20, 1)).containsExactly(20, 0);
            audit();
            assertThat(u.advance(exit)).isEqualTo(COMPLETED);
            assertThat(u.advance(exit)).isEqualTo(COMPLETED);
            assertThat(winning.cashOut(exit, seat.table(), id, 20).phase()).isEqualTo(CLOSED);
            assertThat(db.balance(20, 1)).containsExactly(100, 0);
            UUID next = IDS.next();
            winning.buyIn(next, seat.table(), seat.position(), 21, 1, 25);
            u.advance(next);
            t.advance(next);
            assertThat(winning.buyIn(id, seat.table(), seat.position(), 20, 1, 80).phase()).isEqualTo(CLOSED);
            assertThatThrownBy(() -> winning.cashOut(IDS.next(), seat.table(), id, 20)).isInstanceOf(SQLException.class);
            assertThat(winning.seat(next).balance()).isEqualTo(25);
            audit();
        }
    }

    @Test
    void racingCashOutAndSettlementNeverPayTheSameSeatTwice() throws Exception {
        try (var node = owner("competing", 24, 25, 130); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var escrow = new TableEscrow(node);
            var move = new WalletTransfers(node);
            UUID a = IDS.next();
            UUID b = IDS.next();
            escrow.buyIn(a, 130, 1, 24, 1, 80);
            escrow.buyIn(b, 130, 2, 25, 1, 80);
            for (UUID id : List.of(a, b)) {
                move.advance(id);
                move.advance(id);
            }
            UUID exit = IDS.next();
            var settle = pool.submit(() -> {
                try {
                    return escrow.settle(IDS.next(), 130, 1, Map.of(a, -20L, b, 20L), 0);
                } catch (SQLException conflict) {
                    if (!"P0002".equals(conflict.getSQLState())) throw conflict;
                    return false;
                }
            });
            var leaving = pool.submit(() -> escrow.cashOut(exit, 130, a, 24));
            long owes = settle.get() ? 60 : 80;
            assertThat(leaving.get().cashOut()).isEqualTo(owes);
            assertThat(move.advance(exit)).isEqualTo(IN_TRANSIT);
            assertThat(move.advance(exit)).isEqualTo(COMPLETED);
            assertThat(escrow.seat(b).balance()).isEqualTo(160 - owes);
            assertThat(db.balance(24, 1)).containsExactly(20 + owes, 0);
            assertThat(escrow.seat(a).balance()).isZero();
            audit();
        }
    }

    @Test
    void settleConservesFeeAndClosesZeroSeatOnceAcrossOwnerChange() throws Exception {
        try (var players = owner("players-2", 22, 23); var initial = owner("table", 120)) {
            var old = new TableEscrow(initial);
            var users = new WalletTransfers(players);
            var table = new WalletTransfers(initial);
            UUID a = IDS.next();
            UUID b = IDS.next();
            old.buyIn(a, 120, 1, 22, 2, 40);
            assertThatThrownBy(() -> old.buyIn(IDS.next(), 120, 2, 23, 1, 20)).isInstanceOf(SQLException.class);
            old.buyIn(b, 120, 2, 23, 2, 40);
            for (UUID id : List.of(a, b)) {
                users.advance(id);
                table.advance(id);
            }
            assertThatThrownBy(() -> old.settle(IDS.next(), 120, 1, Map.of(a, 45L, b, -47L), 2))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> old.settle(IDS.next(), 120, 1, Map.of(a, 40L, b, -40L), 2))
                    .isInstanceOf(SQLException.class);
            assertThat(old.seat(a).balance()).isEqualTo(40);
            assertThat(old.seat(b).balance()).isEqualTo(40);
            UUID round = IDS.next();
            var moves = Map.of(a, 38L, b, -40L);
            assertThatThrownBy(() -> old.settle(a, 120, 1, moves, 2)).isInstanceOf(IllegalArgumentException.class);
            assertThat(old.settle(round, 120, 1, moves, 2)).isTrue();
            assertThatThrownBy(() -> old.cashOut(round, 120, b, 23)).isInstanceOf(IllegalArgumentException.class);
            try (var takeover = owner("table-new",120)) {
                var active = new TableEscrow(takeover);
                assertThatThrownBy(() -> old.settle(round, 120, 1, moves, 2)).isInstanceOf(SQLTransientException.class);
                assertThat(active.settle(round, 120, 1, moves, 2)).isFalse();
                assertThatThrownBy(() -> active.settle(round, 120, 1, Map.of(a,37L,b,-39L), 2))
                        .isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> active.settle(IDS.next(), 120, 1, moves, 2)).isInstanceOf(SQLException.class);
                assertThat(active.seat(a).balance()).isEqualTo(78);
                assertThat(active.seat(b).balance()).isZero();
                UUID empty = IDS.next();
                assertThat(active.cashOut(empty, 120, b, 23).phase()).isEqualTo(CLOSED);
                assertThat(active.cashOut(empty, 120, b, 23).cashOut()).isZero();
                assertThat(db.count("SELECT count(*) FROM wallet_transfer WHERE request_id=?", empty)).isZero();
                assertThatThrownBy(() -> active.settle(IDS.next(),120,2,Map.of(a,-5L,b,4L),1))
                        .isInstanceOf(SQLException.class);
                UUID exit = IDS.next();
                assertThat(active.cashOut(exit, 120, a, 22).cashOut()).isEqualTo(78);
                assertThat(new WalletTransfers(takeover).advance(exit)).isEqualTo(IN_TRANSIT);
                assertThat(users.advance(exit)).isEqualTo(COMPLETED);
                assertThat(active.cashOut(exit, 120, a, 22).phase()).isEqualTo(CLOSED);
            }
            db.exec("SELECT * FROM bzn_wallet_apply(bzn_wallet_account_id(4,120,2))");
            assertThat(db.balance(AccountIds.of(AccountIds.FEE,120,2))).containsExactly(2,0);
            assertThat(db.balance(22, 2)).containsExactly(88,0);
            assertThat(db.balance(23, 2)).containsExactly(10,0);
            assertThat(db.balance(22, 1)).containsExactly(100,0);
            audit();
        }
    }
}
