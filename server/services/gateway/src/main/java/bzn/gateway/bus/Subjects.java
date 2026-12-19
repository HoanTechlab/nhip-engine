package bzn.gateway.bus;

/** Subject NATS (ADR-0010). */
public final class Subjects {

    public static final String LOBBY_CHAT = "lobby.chat.v1";
    public static final String DIRECTORY = "lobby.directory.v1";
    public static final String LOBBY = "lobby.commands.v1";
    public static final String PRESENCE = "lobby.presence.v1";
    public static final String WALLET_BALANCES = "wallet.balances";

    private Subjects() {
    }

    public static String jackpots(String region) {
        return "wallet." + region + ".jackpots.v1";
    }

    public static String roomIn(long room) {
        return "room." + Long.toUnsignedString(room) + ".in";
    }

    public static String roomOut(long room) {
        return "room." + Long.toUnsignedString(room) + ".out";
    }

    public static String userOut(long user) {
        return "user." + Long.toUnsignedString(user) + ".out";
    }
}
