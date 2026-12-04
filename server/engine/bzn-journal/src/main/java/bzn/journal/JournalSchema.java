package bzn.journal;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;

/** Migration của schema journal (Flyway, thư mục {@code db/journal}). */
public final class JournalSchema {

    public static final String LOCATION = "classpath:db/journal";

    private JournalSchema() {
    }

    public static void migrate(DataSource dataSource) {
        Flyway.configure()
                .dataSource(dataSource)
                .locations(LOCATION)
                .table("flyway_journal_history")
                .load()
                .migrate();
    }
}
