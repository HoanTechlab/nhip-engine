package bzn.wallet;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;

/** Migration của schema ví (Flyway, thư mục {@code db/wallet}). */
public final class WalletSchema {

    public static final String LOCATION = "classpath:db/wallet";

    private WalletSchema() {
    }

    public static void migrate(DataSource dataSource) {
        Flyway.configure()
                .dataSource(dataSource)
                .locations(LOCATION)
                .table("flyway_wallet_history")
                .load()
                .migrate();
    }
}
