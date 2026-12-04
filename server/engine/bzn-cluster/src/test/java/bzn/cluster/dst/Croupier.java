package bzn.cluster.dst;

import bzn.cluster.dst.Messages.AdvanceMsg;
import bzn.cluster.dst.Messages.RoundReplyMsg;
import bzn.testkit.dst.Message;
import bzn.testkit.dst.SimNetwork;
import bzn.testkit.dst.SimNode;
import bzn.testkit.dst.Simulation;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Nhịp ván: định kỳ gửi "chuyển ván" tới chủ (đoán) của từng phòng: khoá cược, rồi mở ván mới. */
final class Croupier extends SimNode {

    private final List<String> nodes;
    private final List<Long> rooms;
    private final Map<Long, String> guess = new LinkedHashMap<>();
    private boolean running = true;

    Croupier(Simulation sim, SimNetwork net, List<String> nodes, List<Long> rooms) {
        super(sim, net, "croupier");
        this.nodes = nodes;
        this.rooms = rooms;
    }

    void halt() {
        running = false;
    }

    @Override
    protected void onStart() {
        loop();
    }

    private void loop() {
        if (!running) {
            return;
        }
        for (long room : rooms) {
            String node = guess.computeIfAbsent(room, r -> nodes.get(sim.random().nextInt(nodes.size())));
            send(node, new AdvanceMsg(room));
        }
        after(sim.between(300, 1_200), "advance", this::loop);
    }

    @Override
    protected void onMessage(Message m) {
        if (m.payload() instanceof RoundReplyMsg r) {
            if (r.reply().moved()) {
                guess.remove(r.roomId());
            } else {
                guess.put(r.roomId(), m.from());
            }
        }
    }
}
