package bzn.gateway.session;

import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Các phiên đang giữ trên gateway này, tra theo mã phiên. */
public final class SessionRegistry {

    private final ConcurrentMap<String, Session> sessions = new ConcurrentHashMap<>();

    public void add(Session s) {
        sessions.put(s.id, s);
    }

    public Session get(String id) {
        return sessions.get(id);
    }

    public boolean remove(Session s) {
        return sessions.remove(s.id, s);
    }

    public Collection<Session> all() {
        return sessions.values();
    }

    public int size() {
        return sessions.size();
    }
}
