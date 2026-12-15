package bzn.wallet.pg;

import bzn.core.id.Uuid7;
import bzn.wallet.api.AccountIds;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

/** Ví nội bộ của bàn. Chủ phòng phải ghi quyết định và mã thao tác trước khi gọi. */
public final class TableEscrow {
    public enum Phase { FUNDING, DECLINED, ACTIVE, RETURNING, CLOSED }

    public record Seat(UUID entry, long table, int position, long player, int currency, long balance,
                       Phase phase, UUID exit, Long cashOut) {}

    private final PgWalletService wallet;
    private final WalletTransfers transfers;

    public TableEscrow(PgWalletService wallet) {
        this.wallet = Objects.requireNonNull(wallet);
        this.transfers = new WalletTransfers(wallet);
    }

    @FunctionalInterface
    private interface Mutation<T> {
        T run(Connection c) throws SQLException;
    }

    private <T> T mutate(UUID id, long table, String operation, Mutation<T> action) throws SQLException {
        if (table <= 0 || id == null || !Uuid7.isV7(id) || id.compareTo(wallet.oldestOnline()) < 0) {
            throw new IllegalArgumentException("Mã bàn hoặc mã lệnh không hợp lệ");
        }
        try (var c = wallet.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (var bounds = c.createStatement()) {
                bounds.execute("SET LOCAL lock_timeout='2s'");
            }
            transfers.fence(c, AccountIds.partition(table));
            try (var reserve = c.prepareStatement("""
                    INSERT INTO wallet_escrow_command(request_id,table_id,operation) VALUES(?,?,?)
                    ON CONFLICT(request_id) DO NOTHING
                    """)) {
                reserve.setObject(1, id);
                reserve.setLong(2, table);
                reserve.setString(3, operation);
                if (reserve.executeUpdate() == 0) {
                    try (var previous = c.prepareStatement("""
                            SELECT 1 FROM wallet_escrow_command WHERE request_id=? AND table_id=? AND operation=?
                            """)) {
                        previous.setObject(1, id);
                        previous.setLong(2, table);
                        previous.setString(3, operation);
                        try (var result = previous.executeQuery()) {
                            if (!result.next()) throw new IllegalArgumentException("Đã dùng mã cho thao tác khác");
                        }
                    }
                }
            }
            T result = action.run(c);
            c.commit();
            return result;
        }
    }

    public Seat buyIn(UUID id, long table, int position, long player, int currency, long amount) throws SQLException {
        if (position < 0 || player <= 0 || (currency != 1 && currency != 2) || amount <= 0) {
            throw new IllegalArgumentException("Thông tin nhận ghế không hợp lệ");
        }
        return mutate(id, table, "ENTER", c -> {
            try (var open = c.prepareStatement("SELECT bzn_wallet_seat_enter(?,?,?,?,?,?)")) {
                open.setObject(1, id);
                open.setLong(2, table);
                open.setInt(3, position);
                open.setLong(4, player);
                open.setInt(5, currency);
                open.setLong(6, amount);
                open.execute();
            }
            return seat(c, id);
        });
    }

    /** Hoàn toàn bộ về đúng chủ ghế. Chỉ CLOSED xác nhận không còn tiền đang về. */
    public Seat cashOut(UUID id, long table, UUID entry, long player) throws SQLException {
        if (entry == null || entry.equals(id) || player <= 0) throw new IllegalArgumentException("Thiếu mã nhận ghế");
        return mutate(id, table, "EXIT", c -> {
            try (var leave = c.prepareStatement("SELECT bzn_wallet_seat_leave(?,?,?,?)")) {
                leave.setObject(1, id);
                leave.setLong(2, table);
                leave.setObject(3, entry);
                leave.setLong(4, player);
                leave.execute();
            }
            return seat(c, entry);
        });
    }

    /** Trả true khi ghi lần đầu, false khi đã ghi cùng quyết định. Mỗi khoá là mã lần nhận ghế. */
    public boolean settle(UUID id, long table, long round, Map<UUID, Long> changes, long fee) throws SQLException {
        var ordered = new TreeMap<>(changes);
        if (round <= 0 || fee < 0 || ordered.size() < 2 || ordered.size() > Short.MAX_VALUE - 1
                || ordered.containsValue(null)) throw new IllegalArgumentException("Quyết toán không hợp lệ");
        return mutate(id, table, "SETTLE", c -> {
            try (var settle = c.prepareStatement("SELECT bzn_wallet_table_settle(?,?,?,?,?,?)")) {
                settle.setObject(1, id);
                settle.setLong(2, table);
                settle.setLong(3, round);
                settle.setArray(4, c.createArrayOf("uuid", ordered.keySet().toArray(UUID[]::new)));
                settle.setArray(5, c.createArrayOf("int8", ordered.values().toArray(Long[]::new)));
                settle.setLong(6, fee);
                try (var result = settle.executeQuery()) {
                    result.next();
                    return result.getBoolean(1);
                }
            }
        });
    }

    public Seat seat(UUID entry) throws SQLException {
        try (var c = wallet.dataSource().getConnection()) {
            return seat(c, entry);
        }
    }

    private static Seat seat(Connection c, UUID entry) throws SQLException {
        try (var load = c.prepareStatement("""
                SELECT table_id,position,player_id,currency,available,phase,exit_id,cash_out
                FROM wallet_seat_balance WHERE entry_id=?
                """)) {
            load.setObject(1, entry);
            try (var r = load.executeQuery()) {
                if (!r.next()) throw new IllegalArgumentException("Mã nhận ghế không tồn tại");
                return new Seat(entry, r.getLong(1), r.getInt(2), r.getLong(3), r.getInt(4), r.getLong(5),
                        Phase.valueOf(r.getString(6)), r.getObject(7, UUID.class), r.getObject(8, Long.class));
            }
        }
    }
}
