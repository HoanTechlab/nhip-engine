package bzn.fixture;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.GameRules;
import bzn.cluster.room.StateRules;

public record Versioned(int version, boolean compatible) implements GameModule, StateRules.PlayerView {
    public String id() { return "versioned"; }
    public GameRules create(Context context) { return this; }
    public boolean readsVersion(int old) { return old == version || compatible && old > 0 && old < version; }
    public byte[] initialState() { return new byte[]{1}; }
    public byte[] view(byte[] state) { return new byte[]{0}; }
    public byte[] forPlayer(byte[] state, long user) { return new byte[]{(byte) user, state[0]}; }
    public Transition apply(byte[] state, long user, int command, byte[] data) {
        return new Transition(data, data);
    }
}
