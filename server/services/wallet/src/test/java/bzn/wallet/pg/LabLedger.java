package bzn.wallet.pg;

import static bzn.wallet.pg.WalletDb.GAME;
import static bzn.wallet.pg.WalletDb.POT;
import static java.lang.Math.addExact;
import static java.lang.Math.subtractExact;

import bzn.core.id.Uuid7;
import bzn.wallet.api.TxState;
import bzn.wallet.api.WalletRequest;
import bzn.wallet.api.WalletResult;
import bzn.wallet.api.WalletStatus;
import java.util.Arrays;
import java.util.HashMap;
import java.util.UUID;

/** Mô hình riêng của phép thử balanced, một luồng ghi. Không dùng làm ví dịch vụ. */
final class LabLedger {
    private record Tx(WalletRequest first, int account, TxState state, long payout) {}

    // Chặn tăng kích thước bảng băm giữa lượt. Giới hạn cứng của JournalDrill là 650.000 giao dịch.
    private final HashMap<UUID, Tx> txs = HashMap.newHashMap(JournalDrill.LIMIT);
    private final HashMap<UUID, UUID> actions = HashMap.newHashMap(JournalDrill.LIMIT);
    private final long first;
    private final long[] available;
    private final long[] held;
    private final long[] version;
    private final long[] house = new long[2];
    private final long[] pot = new long[2];

    LabLedger(long first, int players, long initial) {
        if (first < 1 || players < 1 || players > 20_000 || initial < 0) throw new IllegalArgumentException();
        this.first = first;
        available = new long[players * 2];
        Arrays.fill(available, initial);
        held = new long[available.length];
        version = new long[available.length];
        Arrays.fill(version, 1); // bzn_wallet_open_players tạo phiên bản đầu tiên khi khởi tạo ví.
    }

    int size() { return txs.size(); }
    long available(int i) { return available[i]; }
    long held(int i) { return held[i]; }
    long house(int i) { return house[i]; }
    long pot(int i) { return pot[i]; }

    TxState state(UUID id) {
        Tx tx = txs.get(id);
        return tx == null ? null : tx.state;
    }

    static boolean supports(WalletRequest r) {
        if (r.txId() == null || !Uuid7.isV7(r.txId()) || r.userId() <= 0) return false;
        return switch (r) {
            case WalletRequest.Spin s -> s.game() == GAME && s.pot() == POT && !s.jackpot()
                    && s.actionId() != null && Uuid7.isV7(s.actionId()) && s.bet() > 0 && s.win() >= 0
                    && s.contribution() >= 0 && s.contribution() <= s.bet() && currency(s.currency());
            case WalletRequest.Hold h -> h.game() == GAME && h.amount() > 0 && currency(h.currency());
            case WalletRequest.Settle s -> s.payout() >= 0;
            default -> false;
        };
    }

    private static boolean currency(int cur) { return cur == WalletDb.VND || cur == WalletDb.CHIP; }

    /** Trạng thái chỉ thuộc luồng ghi. Lỗi số học hoặc lỗi ghi phải bỏ cả bản này và phát lại từ đĩa. */
    WalletResult apply(WalletRequest r) {
        if (!supports(r)) return WalletResult.of(WalletStatus.INVALID);
        Tx old = txs.get(r.txId());
        if (old != null && old.first.userId() != r.userId()) return WalletResult.of(WalletStatus.MISMATCH);
        if (r instanceof WalletRequest.Settle s) return settle(s, old);
        if (old != null) {
            return old.first.equals(r) ? result(WalletStatus.DUPLICATE, old) : WalletResult.of(WalletStatus.MISMATCH);
        }
        long offset = r.userId() - first;
        if (offset < 0 || offset >= available.length / 2) return WalletResult.of(WalletStatus.NO_ACCOUNT);
        int cur;
        long bet;
        if (r instanceof WalletRequest.Spin s) {
            if (actions.putIfAbsent(s.actionId(), s.txId()) != null) return WalletResult.of(WalletStatus.MISMATCH);
            cur = s.currency() - 1;
            bet = s.bet();
        } else {
            var h = (WalletRequest.Hold) r;
            cur = h.currency() - 1;
            bet = h.amount();
        }
        int i = (int) offset * 2 + cur;
        if (available[i] < bet) {
            return save(r, new Tx(r, i, TxState.REJECTED, 0), WalletStatus.INSUFFICIENT_FUNDS);
        }
        available[i] -= bet;
        version[i] = Math.incrementExact(version[i]);
        if (r instanceof WalletRequest.Spin s) {
            available[i] = addExact(available[i], s.win());
            house[cur] = addExact(house[cur], bet - s.contribution() - s.win());
            pot[cur] = addExact(pot[cur], s.contribution());
            return save(r, new Tx(r, i, TxState.COMMITTED, s.win()), WalletStatus.OK);
        }
        held[i] = addExact(held[i], bet);
        return save(r, new Tx(r, i, TxState.PENDING, 0), WalletStatus.OK);
    }

    private WalletResult settle(WalletRequest.Settle s, Tx old) {
        if (old == null) return WalletResult.of(WalletStatus.NOT_FOUND);
        if (!(old.first instanceof WalletRequest.Hold h)) return WalletResult.of(WalletStatus.MISMATCH);
        if (old.state == TxState.POSTED) {
            return s.payout() == old.payout ? result(WalletStatus.DUPLICATE, old)
                    : WalletResult.of(WalletStatus.MISMATCH);
        }
        if (old.state != TxState.PENDING) return result(WalletStatus.NOT_PENDING, old);
        int i = old.account;
        held[i] = subtractExact(held[i], h.amount());
        if (held[i] < 0) throw new IllegalStateException("Khoản giữ bị âm");
        available[i] = addExact(available[i], s.payout());
        house[i % 2] = addExact(house[i % 2], h.amount() - s.payout());
        version[i] = Math.incrementExact(version[i]);
        return save(s, new Tx(h, i, TxState.POSTED, s.payout()), WalletStatus.OK);
    }

    private WalletResult save(WalletRequest r, Tx tx, WalletStatus status) {
        txs.put(r.txId(), tx);
        return result(status, tx);
    }

    private WalletResult result(WalletStatus status, Tx tx) {
        int i = tx.account;
        return new WalletResult(status, tx.state, available[i], held[i], version[i]);
    }
}
