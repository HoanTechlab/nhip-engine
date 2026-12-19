package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.StateRules;
import bzn.cluster.room.TableRules;
import bzn.fixture.Versioned;
import bzn.journal.JdbcJournalStore;
import bzn.journal.JournalSchema;
import bzn.testkit.containers.BznContainers;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

class RoomCatalogTest {
    private static final String BINDINGS = "BZN_ROOM_BINDINGS";

    @Test
    void runsWithoutAnyGameAndRejectsMissingOrDuplicateProviders() {
        var manual = new RoomCatalog(Map.of(BINDINGS, "30:manual:7"), List.of());
        assertThat(manual.rooms()).containsExactly(30L);
        assertThat(manual.usesWallet()).isTrue();
        assertThat(RoomCatalog.load(Map.of(BINDINGS, "31:test-counter:0")).usesWallet()).isFalse();
        assertThat(manual.config(30, null, ignored -> { }).rules()).isNull();
        assertThatThrownBy(() -> new RoomCatalog(Map.of(BINDINGS, "30:uninstalled:7"), List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("uninstalled");
        assertThatThrownBy(() -> RoomCatalog.load(Map.of(BINDINGS, "30:manual:7,30:test-counter:0")))
                .isInstanceOf(IllegalArgumentException.class);
        var module = ServiceLoader.load(GameModule.class).findFirst().orElseThrow();
        assertThatThrownBy(() -> new RoomCatalog(Map.of(BINDINGS, "30:manual:7"), List.of(module, module)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsUnpinnedOrMismatchingRulesBeforeServingRooms() {
        var counter = ServiceLoader.load(GameModule.class).stream().filter(p -> p.get().id().equals("test-counter"))
                .findFirst().orElseThrow();
        String hash = RulePackage.inspect(counter.type());
        int version = counter.get().create(new GameModule.Context(15, n -> 0, 0)).version();
        String valid = "test-counter:" + version + ":" + hash;
        var key = "BZN_ROOM_RULE_PINS";
        assertThat(RoomCatalog.load(Map.of(BINDINGS, "15:test-counter:0,16:test-counter:0", key, valid))
                .rooms()).containsExactlyInAnyOrder(15L, 16L);
        for (var bad : List.of("", valid + "," + valid, "test-counter:0:" + hash,
                "test-counter:999:" + hash, "missing:1:" + hash, valid + ",missing:1:" + hash,
                "test-counter:" + version + ":" + "0".repeat(64))) {
            assertThatThrownBy(() -> RoomCatalog.load(Map.of(BINDINGS, "15:test-counter:0", key, bad)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void onlyVerifiedTableModulesMayDecideHands() throws Exception {
        var catalog = RoomCatalog.load(Map.of(BINDINGS, "77:test-duel:0,78:test-counter:0"));
        assertThatThrownBy(catalog::tables).isInstanceOf(IllegalStateException.class);
        assertThat(catalog.usesWallet()).isTrue();
        try (var postgres = BznContainers.postgres()) {
            postgres.start();
            var db = new PGSimpleDataSource();
            db.setUrl(postgres.getJdbcUrl());
            db.setUser(postgres.getUsername());
            db.setPassword(postgres.getPassword());
            JournalSchema.migrate(db);
            catalog.register(db);
            var table = catalog.tables().get(77L);
            assertThat(catalog.tables()).containsOnlyKeys(77L);
            assertThat(table.pin()).isEqualTo(catalog.pins().get(77L));
            assertThat(table.rules().winner(1, 3)).isEqualTo(TableRules.Winner.FIRST);
            assertThat(table.rules().winner(1, 2)).isEqualTo(TableRules.Winner.SECOND);
            assertThat(table.rules().winner(2, 2)).isEqualTo(TableRules.Winner.DRAW);
            TableRules other = (first, second) -> TableRules.Winner.SECOND;
            assertThat(DuelTable.decideWinner(other, 1, 3)).isEqualTo(TableRules.Winner.SECOND);
            assertThat(DuelTable.decideWinner(other, 1, 0)).isEqualTo(TableRules.Winner.DRAW);
            assertThatThrownBy(() -> table.rules().apply(new byte[1], 1, 1, new byte[0]))
                    .isInstanceOf(IllegalArgumentException.class);
            try (var c = db.getConnection(); var sql = c.createStatement()) {
                sql.execute("INSERT INTO room_seating VALUES(77,2,15000),(78,2,15000)");
                sql.execute("INSERT INTO duel_table(room_id,currency,buy_in,stake,fee,move_ms) "
                        + "VALUES(77,1,20,10,1,4000)");
                catalog.verify(db);
                DuelTable.verifyBinding(c, 77, table);
                assertThatThrownBy(() -> DuelTable.verifyBinding(c, 78, table))
                        .isInstanceOf(IllegalStateException.class);
                var old = new DuelTable.Binding(table.module(), java.util.UUID.randomUUID(), table.rules());
                assertThatThrownBy(() -> DuelTable.verifyBinding(c, 77, old))
                        .isInstanceOf(IllegalStateException.class);
                sql.execute("INSERT INTO duel_table(room_id,currency,buy_in,stake,fee,move_ms) "
                        + "VALUES(78,1,20,10,1,4000)");
                assertThatThrownBy(() -> catalog.verify(db)).isInstanceOf(IllegalStateException.class);
                assertThatThrownBy(catalog::tables).isInstanceOf(IllegalStateException.class);
                sql.execute("INSERT INTO lobby_seat VALUES(uuidv7(),77,0,44,100,true,NULL)");
                sql.execute("INSERT INTO duel_entry(reservation_id,room_id,player,position,currency,buy_in,stake,fee,phase) "
                        + "SELECT reservation_id,77,44,0,1,20,10,1,'FUNDING' FROM lobby_seat WHERE room_id=77");
                assertThatThrownBy(() -> PackageUpgrade.checkTable(c, 77, table.rules()))
                        .isInstanceOf(IllegalStateException.class);
                sql.execute("UPDATE duel_entry SET phase='DECLINED' WHERE room_id=77");
                PackageUpgrade.checkTable(c, 77, table.rules());
                assertThatThrownBy(() -> PackageUpgrade.checkTable(c, 77, null))
                        .isInstanceOf(IllegalStateException.class);
            }
        }
    }

    @Test
    void upgradeIsAtomicAndOldNodesCannotClaimTheNewBinding() throws Exception {
        var env = Map.of(BINDINGS, "37:versioned:0");
        var first = new RoomCatalog(env, List.of(new Versioned(1, false)));
        var second = new RoomCatalog(env, List.of(new Versioned(2, true)));
        var incompatible = new RoomCatalog(env, List.of(new Versioned(2, false)));
        try (var postgres = BznContainers.postgres()) {
            postgres.start();
            var db = new PGSimpleDataSource();
            db.setUrl(postgres.getJdbcUrl());
            db.setUser(postgres.getUsername());
            db.setPassword(postgres.getPassword());
            JournalSchema.migrate(db);
            first.register(db);
            first.verify(db);
            var original = new JdbcJournalStore(db, first.pins());
            assertThat(new JdbcJournalStore(db).fence(37, "old", 0)).isEmpty();
            assertThat(original.fence(37, "A", 0)).hasValue(1);
            original.renewNode("A", "c1", 60_000);
            assertThatThrownBy(() -> second.upgrade(db, 37, 1, 0)).isInstanceOf(IllegalStateException.class);
            try (var c = db.getConnection(); var s = c.createStatement()) {
                s.execute("UPDATE room_rule_package SET package_sha256=repeat('0',64) WHERE module_id='versioned'");
                var extended = new RoomCatalog(Map.of(BINDINGS, "37:versioned:0,38:versioned:0"),
                        List.of(new Versioned(1, false)));
                assertThatThrownBy(() -> extended.register(db)).isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("nội dung khác");
                assertThat(original.head(38)).isEmpty();
                assertThatThrownBy(() -> first.verify(db)).isInstanceOf(IllegalStateException.class);
                assertThatThrownBy(first::pins).isInstanceOf(IllegalStateException.class);
                assertThat(original.fence(37, "B", 1)).isEmpty();
                s.execute("UPDATE room_rule_package SET package_sha256="
                        + "(SELECT package_sha256 FROM room_module WHERE room_id=37)");
                s.execute("UPDATE room_module SET accepting=false WHERE room_id=37");
                assertThatThrownBy(() -> second.upgrade(db, 37, 1, 0)).isInstanceOf(IllegalStateException.class);
                assertThat(original.release(37, "A", 1)).isTrue();
                assertThatThrownBy(() -> second.upgrade(db, 37, 1, 7)).isInstanceOf(IllegalStateException.class);
                assertThatThrownBy(() -> incompatible.upgrade(db, 37, 1, 0)).isInstanceOf(IllegalStateException.class);
                s.execute("UPDATE room_module SET package_sha256=repeat('0',64) WHERE room_id=37");
                assertThatThrownBy(() -> first.verify(db)).isInstanceOf(IllegalStateException.class);
                s.execute("UPDATE room_module m SET package_sha256=h.package_sha256 FROM room_package_history h "
                        + "WHERE h.room_id=m.room_id");
                first.verify(db);
                second.upgrade(db, 37, 1, 0);
                assertThat(original.head(37).orElseThrow().lastSeq()).isOne();
                assertThat(original.fence(37, "A", 2)).isEmpty();
                assertThatThrownBy(() -> first.verify(db)).isInstanceOf(IllegalStateException.class);
                assertThatThrownBy(() -> first.register(db)).isInstanceOf(IllegalStateException.class);
                second.verify(db);
                var upgraded = new JdbcJournalStore(db, second.pins());
                assertThat(upgraded.fence(37, "B", 2)).hasValue(3);
                try (var r = s.executeQuery("SELECT rules_version,view_scope,accepting FROM room_module")) {
                    assertThat(r.next()).isTrue();
                    assertThat(r.getInt(1)).isEqualTo(2);
                    assertThat(r.getString(2)).isEqualTo("player");
                    assertThat(r.getBoolean(3)).isFalse();
                }
                assertThat(upgraded.readAfter(37, 0)).hasSize(1);
            }
        }
    }

    @Test
    void legacyFlagsAndExplicitBindingsResolveToTheSameModulesAcrossNodes() throws Exception {
        var legacy = RoomCatalog.load(Map.of("BZN_ROOM_IDS", "1,4,5", "BZN_ROOM_GAME", "7",
                "BZN_ROOM_BAU_CUA_ID", "4", "BZN_ROOM_MINI_POKER_ID", "5"));
        var explicit = RoomCatalog.load(Map.of(BINDINGS, "4:bau-cua:4,1:manual:7,5:mini-poker:5"));
        var conflict = RoomCatalog.load(Map.of(BINDINGS, "1:manual:7,4:bau-cua:40,5:mini-poker:5,6:test-counter:0"));
        try (var postgres = BznContainers.postgres()) {
            postgres.start();
            var ds = new PGSimpleDataSource();
            ds.setUrl(postgres.getJdbcUrl());
            ds.setUser(postgres.getUsername());
            ds.setPassword(postgres.getPassword());
            JournalSchema.migrate(ds);
            try (var c = ds.getConnection(); var s = c.createStatement()) {
                s.execute("SELECT bzn_room_create(5)");
                s.execute("INSERT INTO room_journal(day, room_id, seq, owner_epoch, kind, payload)"
                        + " VALUES (bzn_utc_today(), 5, 1, 1, 13, ''::bytea)");
            }
            var wrongType = RoomCatalog.load(Map.of(BINDINGS, "5:test-counter:0"));
            assertThatThrownBy(() -> wrongType.register(ds)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Lịch sử");
            legacy.register(ds);
            explicit.verify(ds);
            explicit.register(ds);
            assertThatThrownBy(() -> conflict.register(ds)).isInstanceOf(IllegalStateException.class);
            explicit.verify(ds);
            try (var c = ds.getConnection(); var s = c.createStatement();
                 var result = s.executeQuery("SELECT count(*) FROM room_head WHERE room_id = 6")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getLong(1)).isZero();
            }
            var changedWindow = RoomCatalog.load(Map.of(BINDINGS, "4:bau-cua:4,1:manual:7,5:mini-poker:5",
                    "BZN_ROOM_BAU_CUA_BET_MS", "12001"));
            assertThatThrownBy(() -> changedWindow.verify(ds)).isInstanceOf(IllegalStateException.class);
            var extended = RoomCatalog.load(Map.of(BINDINGS, "1:manual:7,4:bau-cua:4,5:mini-poker:5,6:test-counter:0"));
            extended.register(ds);
            assertThatThrownBy(() -> explicit.verify(ds)).isInstanceOf(IllegalStateException.class);
            var config = extended.config(6, null, ignored -> { });
            assertThat(config.rules()).isInstanceOf(StateRules.class);
            assertThat(config.wallet()).isNull();
            try (var c = ds.getConnection(); var s = c.createStatement()) {
                s.execute("UPDATE room_module SET rules_version=2 WHERE room_id=6");
            }
            assertThatThrownBy(() -> extended.verify(ds)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("phòng 6");
            assertThatThrownBy(() -> extended.register(ds)).isInstanceOf(IllegalStateException.class);
        }
    }
}
