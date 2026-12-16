package bzn.wallet.pg;

/** Chỉ gọi từ bộ đo biệt lập, không dùng URL kết nối của CellDrill. */
public final class JournalDrill {
    static final int LIMIT = 650_000;

    private JournalDrill() {}

    public static void main(String[] args) throws Exception {
        int seconds = Integer.parseInt(args[0]);
        int rate = Integer.parseInt(args[1]);
        int batch = Integer.parseInt(args[2]);
        int linger = Integer.parseInt(args[3]);
        if (seconds < 1 || seconds > 60 || rate < 50 || rate % 50 != 0 || (long) seconds * rate > LIMIT) {
            throw new IllegalArgumentException("Ngoài giới hạn bài thử");
        }
        var db = new WalletDb("jdbc:postgresql://127.0.0.1:5432/bzn_wallet_lab",
                "postgres", System.getenv("POSTGRES_PASSWORD"));
        db.ds.setSocketTimeout(10);
        db.ds.setConnectTimeout(5);
        CellDrill.journalTrial(db, 1, 3, 1500, batch, linger);
        CellDrill.journalTrial(db, 2, seconds, rate, batch, linger);
    }
}
