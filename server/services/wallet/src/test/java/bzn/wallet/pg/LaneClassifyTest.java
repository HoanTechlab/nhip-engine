package bzn.wallet.pg;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.id.Uuid7;
import bzn.core.id.Uuid7Generator;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletStatus;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

/** T-W0-ERR: lỗi của một lệnh đã rollback chỉ thành kết quả cuối khi chắc chắn (W0b). */
class LaneClassifyTest {

    private static final UUID OLDEST = Uuid7.lowerBound(Instant.parse("2026-11-01T00:00:00Z").toEpochMilli());

    private static UUID idAt(String instant) {
        long ms = Instant.parse(instant).toEpochMilli();
        return new Uuid7Generator(() -> ms, new Random(ms)).next();
    }

    private static WalletRequest hold(UUID tx) {
        return new WalletRequest.Hold(tx, 1, 1, 1, 100, 0);
    }

    private static WalletRequest spin(UUID action, UUID tx) {
        return new WalletRequest.Spin(action, tx, 1, 1, 1, 1, 10, 0, 0);
    }

    @Test
    void missingMonthForAnIdInsideTheWindowIsUnknownNotExpired() {
        UUID current = idAt("2026-12-13T10:00:00Z");
        UUID future = idAt("2031-05-20T00:00:00Z");
        assertThat(Lane.classify(Lane.CHECK_VIOLATION, hold(current), OLDEST)).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
        assertThat(Lane.classify(Lane.CHECK_VIOLATION, hold(future), OLDEST)).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
        assertThat(Lane.classify(Lane.CHECK_VIOLATION, spin(future, current), OLDEST))
                .isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
    }

    @Test
    void idsOlderThanTheOldestOnlinePartitionStayExpired() {
        UUID old = idAt("2026-09-15T00:00:00Z");
        UUID current = idAt("2026-12-13T10:00:00Z");
        assertThat(Lane.classify(Lane.CHECK_VIOLATION, hold(old), OLDEST)).isEqualTo(WalletStatus.TX_EXPIRED);
        assertThat(Lane.classify(Lane.CHECK_VIOLATION, spin(old, current), OLDEST))
                .isEqualTo(WalletStatus.ACTION_EXPIRED);
        assertThat(Lane.classify(Lane.CHECK_VIOLATION, spin(current, old), OLDEST)).isEqualTo(WalletStatus.TX_EXPIRED);
    }

    @Test
    void rawUniqueViolationIsNeverADuplicateWithoutState() {
        UUID current = idAt("2026-12-13T10:00:00Z");
        assertThat(Lane.classify(Lane.UNIQUE_VIOLATION, hold(current), OLDEST)).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
        assertThat(Lane.classify(Lane.UNIQUE_VIOLATION, hold(idAt("2026-09-15T00:00:00Z")), OLDEST))
                .isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
    }

    @Test
    void otherFailuresAskTheCallerToRetryWithTheSameId() {
        UUID current = idAt("2026-12-13T10:00:00Z");
        for (String state : new String[] {"40001", "40P01", "57014", "08006", "XX000", "22003", null}) {
            assertThat(Lane.classify(state, hold(current), OLDEST)).as(state).isEqualTo(WalletStatus.OUTCOME_UNKNOWN);
        }
    }

    @Test
    void constraintNameSeparatesBadDataFromAMissingPartition() {
        var check = new PSQLException(new ServerErrorMessage("SERROR\0VERROR\0C23514\0Mnew row for relation \"account\""
                + " violates check constraint \"account_held_check\"\0taccount\0naccount_held_check\0"));
        var noPartition = new PSQLException(new ServerErrorMessage("SERROR\0VERROR\0C23514\0Mno partition of relation"
                + " \"tx_registry\" found for row\0ttx_registry\0"));
        assertThat(check.getSQLState()).isEqualTo(Lane.CHECK_VIOLATION);
        assertThat(Lane.constraintOf(check)).isEqualTo("account_held_check");
        assertThat(Lane.constraintOf(noPartition)).isNull();
        assertThat(Lane.constraintOf(new SQLException("x", Lane.CHECK_VIOLATION))).isNull();
    }
}
