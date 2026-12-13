package bzn.cell;

import bzn.protocol.internal.lobby.v1alpha1.GatewayPresence;
import bzn.protocol.internal.lobby.v1alpha1.OnlineSession;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Chỉ dùng cho con số hiển thị. Mất một phần bản tin không được thay ảnh đầy đủ bằng ảnh thiếu. */
final class LobbyPresence {
    private static final long TTL = Duration.ofSeconds(6).toNanos();

    record Counts(int online, Map<Long, Integer> rooms) { }

    private static final class Source {
        long generation;
        int nextPart;
        long touched;
        long completed;
        List<OnlineSession> staging;
        List<OnlineSession> active;
    }

    private final Map<String, Source> sources = new HashMap<>();
    private Counts cached;
    private long cachedAt;

    synchronized void accept(GatewayPresence batch, long now) {
        if (batch.getInstance().isBlank() || batch.getGeneration() <= 0 || batch.getPart() < 0
                || batch.getPart() >= 2048 || batch.getSessionsCount() > 512) {
            return;
        }
        expire(now);
        Source source = sources.computeIfAbsent(batch.getInstance(), key -> new Source());
        if (batch.getGeneration() > source.generation && batch.getPart() == 0) {
            source.generation = batch.getGeneration();
            source.staging = new ArrayList<>();
            source.nextPart = 0;
        }
        if (source.staging == null || batch.getGeneration() != source.generation
                || batch.getPart() != source.nextPart) {
            return;
        }
        source.touched = now;
        source.nextPart++;
        source.staging.addAll(batch.getSessionsList());
        if (batch.getLast()) {
            source.active = source.staging;
            source.staging = null;
            source.completed = now;
        }
    }

    synchronized Counts counts(long now) {
        expire(now);
        if (cached != null && now - cachedAt < 250_000_000L) {
            return cached;
        }
        var online = new HashSet<Long>();
        Map<Long, Set<Long>> rooms = new HashMap<>();
        for (Source source : sources.values()) {
            if (source.active == null) {
                continue;
            }
            for (var session : source.active) {
                long user = session.getUserId();
                if (user > 0) {
                    online.add(user);
                    for (long id : session.getRoomsList()) {
                        rooms.computeIfAbsent(id, key -> new HashSet<>()).add(user);
                    }
                }
            }
        }
        var counts = new HashMap<Long, Integer>();
        rooms.forEach((id, players) -> counts.put(id, players.size()));
        cachedAt = now;
        cached = new Counts(online.size(), Map.copyOf(counts));
        return cached;
    }

    private void expire(long now) {
        sources.values().removeIf(source -> {
            if (source.active != null && now - source.completed >= TTL) {
                source.active = null;
                cached = null;
            }
            return now - source.touched >= TTL;
        });
    }
}
