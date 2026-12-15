package bzn.wallet.pg;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.testkit.containers.BznContainers;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

class WalletReceiptAuditTest {
    private static final String SCRIPT = "/tmp/wallet-receipts.sql";

    @Test
    void readOnlyAuditReportsOnlyInconsistentActionsAndDistinguishesDetachedMonths() throws Exception {
        try (var pg = BznContainers.postgres()) {
            pg.start();
            var db = new WalletDb(pg).migrate();
            db.openPlayers(17, 17, 1, 1_000);
            pg.copyFileToContainer(MountableFile.forClasspathResource("ops/wallet-receipts.sql"), SCRIPT);
            assertThat(page(pg, null)).containsExactly("PAGE|||0|f");
            // Gồm đủ tiền và không đủ tiền. Các biên nhận hợp lệ đều phải qua được.
            db.exec("""
                    SELECT bzn_wallet_spin(uuidv7(),uuidv7(),bzn_wallet_account_id(1,17,1),
                        bzn_wallet_account_id(2,1,1),NULL,1,0,0,'a'::bytea) FROM generate_series(1,1001)
                    """);
            var first = page(pg, null);
            assertThat(first).hasSize(1);
            var lastId = UUID.fromString(first.getFirst().split("[|]")[1]);
            assertThat(first).containsExactly("PAGE|" + lastId + "||1000|t");
            assertThat(page(pg, lastId)).singleElement().asString().endsWith("||1|f");

            // Chèn riêng các kiểu dữ liệu cũ cần điều tra vào CSDL thử.
            db.exec("""
                    INSERT INTO action_registry(action_id,tx_id,request_hash)
                        SELECT uuidv7(),tx_id,'x' FROM tx_registry WHERE kind=4 LIMIT 1;
                    INSERT INTO action_registry(action_id,tx_id,request_hash)
                        SELECT uuidv7(),tx_id,'y' FROM tx_registry WHERE kind=3 LIMIT 1;
                    INSERT INTO action_registry(action_id,tx_id,request_hash)
                        VALUES (uuidv7(),uuidv7(),'z'), (uuidv7(),'00000000-0000-7000-8000-000000000001','z');
                    WITH bad AS (
                        INSERT INTO tx_registry(tx_id,partition_id,kind,state,request_hash)
                        VALUES (uuidv7(),17,4,2,'x'),(uuidv7(),17,4,7,'x') RETURNING tx_id
                    )
                    INSERT INTO action_registry(action_id,tx_id,request_hash) SELECT uuidv7(),tx_id,'x' FROM bad
                    """);
            var report = page(pg, lastId);
            assertThat(report.stream().map(line -> line.split("[|]")[0])).containsExactlyInAnyOrder(
                    "WRONG_KIND", "WRONG_STATE", "HASH_MISMATCH", "MISSING_TX", "CHECK_PARTITION", "INVALID_DEBIT", "PAGE");
            assertThat(report.getLast()).endsWith("||7|f");
            assertThat(page(pg, lastId)).isEqualTo(report);
            assertThat(db.balance(17, 1)).containsExactly(0, 0);
        }
    }

    private static List<String> page(PostgreSQLContainer pg, UUID after) throws Exception {
        var args = new ArrayList<>(List.of("psql", "-XqAt", "-U", pg.getUsername(), "-d", pg.getDatabaseName()));
        if (after != null) args.addAll(List.of("-v", "after_id=" + after));
        args.addAll(List.of("-f", SCRIPT));
        var result = pg.execInContainer(args.toArray(String[]::new));
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        return result.getStdout().lines().toList();
    }
}
