package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.StateRules;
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
