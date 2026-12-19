package bzn.gateway.session;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Các phiên đang giữ trên gateway này, tra theo mã phiên và theo tài khoản. */
public final class SessionRegistry {

    private final ConcurrentMap<String, Session> sessions = new ConcurrentHashMap<>();
    /** Danh sách theo thứ tự tạo. Chỉ đọc hoặc sửa bên trong compute để giữ khóa của từng tài khoản. */
    private final ConcurrentMap<Long, List<Session>> byUser = new ConcurrentHashMap<>();

    private final ConcurrentMap<String, Set<Session>> byDirectory = new ConcurrentHashMap<>();

    void watch(String module, Session session) {
        byDirectory.compute(module, (key, group) -> {
            Set<Session> users = group == null ? ConcurrentHashMap.newKeySet() : group;
            users.add(session);
            return users;
        });
    }

    void unwatch(String module, Session session) {
        byDirectory.computeIfPresent(module, (key, group) -> {
            group.remove(session);
            return group.isEmpty() ? null : group;
        });
    }

    public void directoryChanged(String module, byte[] frame) {
        var group = byDirectory.get(module);
        if (group != null) for (var session : group) session.sendDirectory(module, frame);
    }

    public void add(Session s) {
        sessions.put(s.id, s);
        byUser.compute(s.userId, (user, list) -> {
            List<Session> next = list == null ? new ArrayList<>(2) : list;
            next.add(s);
            return next;
        });
    }

    public Session get(String id) {
        return sessions.get(id);
    }

    public boolean remove(Session s) {
        if (!sessions.remove(s.id, s)) {
            return false;
        }
        byUser.computeIfPresent(s.userId, (user, list) -> {
            list.remove(s);
            return list.isEmpty() ? null : list;
        });
        return true;
    }

    /** Ảnh các phiên của một tài khoản, cũ nhất trước. */
    public List<Session> ofUser(long userId) {
        List<Session> out = new ArrayList<>();
        byUser.computeIfPresent(userId, (user, list) -> {
            out.addAll(list);
            return list;
        });
        return out;
    }

    public Collection<Session> all() {
        return sessions.values();
    }

    public int size() {
        return sessions.size();
    }
}
