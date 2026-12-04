package bzn.cluster.dst;

import bzn.cluster.dst.Messages.CancelReq;
import bzn.cluster.dst.Messages.CancelResp;
import bzn.cluster.dst.Messages.HoldReq;
import bzn.cluster.dst.Messages.HoldResp;
import bzn.cluster.room.HoldOutcome;
import bzn.testkit.dst.Message;
import bzn.testkit.dst.SimNetwork;
import bzn.testkit.dst.SimNode;
import bzn.testkit.dst.Simulation;
import bzn.testkit.wallet.FakeWalletBook;

/** Ví giả đặt ở "ô khác": không biết gì về thế hệ của phòng, chỉ giữ trạng thái kết thúc theo transferId. */
final class WalletNode extends SimNode {

    private final FakeWalletBook book;
    private final Checker checker;
    private final Env env;

    WalletNode(Simulation sim, SimNetwork net, FakeWalletBook book, Checker checker, Env env) {
        super(sim, net, "wallet");
        this.book = book;
        this.checker = checker;
        this.env = env;
    }

    @Override
    protected void onMessage(Message m) {
        switch (m.payload()) {
            case HoldReq h -> {
                checker.beforeHold(h.roomId(), h.intent());
                if (checker.stale(h.roomId(), h.senderEpoch())) {
                    env.stats.staleWalletCalls++;
                }
                var r = book.hold(h.intent().transferId(), h.intent().userId(), h.intent().amount());
                send(m.from(), new HoldResp(h.reqId(),
                        r == FakeWalletBook.HoldResult.HELD ? HoldOutcome.HELD : HoldOutcome.REJECTED));
            }
            case CancelReq c -> {
                checker.beforeCancel(c.roomId(), c.transferId());
                if (checker.stale(c.roomId(), c.senderEpoch())) {
                    env.stats.staleWalletCalls++;
                }
                book.cancel(c.transferId());
                send(m.from(), new CancelResp(c.reqId()));
            }
            default -> { }
        }
    }
}
