package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.time.Clock;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class LobbyPagesTest {
    @Test
    void sameCursorNeverMixesPublicGroupsOrTheFullDirectory() throws Exception {
        var reading = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var results = new ConcurrentHashMap<String, byte[]>();
        try (var pages = new LobbyPages(Clock.system(), page -> {
            if (page.after() == 99) {
                reading.complete(null);
                release.orTimeout(4, TimeUnit.SECONDS).join();
            }
            return page.publicModuleId().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }, results::put)) {
            pages.submit(new LobbyPages.Page(99, ""), "busy");
            reading.get(3, TimeUnit.SECONDS);
            try {
                for (var key : java.util.List.of("spy", "counter", "")) {
                    for (int i = 0; i < 2; ++i) {
                        assertThat(pages.submit(new LobbyPages.Page(0, key), key + i)).isTrue();
                    }
                }
            } finally {
                release.complete(null);
            }
        }
        assertThat(results).hasSize(7);
        for (var key : java.util.List.of("spy", "counter", "")) {
            for (int i = 0; i < 2; ++i) {
                assertThat(new String(results.get(key + i), java.nio.charset.StandardCharsets.UTF_8)).isEqualTo(key);
            }
        }
    }

    @Test
    void requestsAfterQueryStartsAlwaysReadAgainAndKeepTheirOwnCursor() throws Exception {
        var reading = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var results = new ConcurrentHashMap<String, byte[]>();
        var calls = new AtomicInteger();
        try (var pages = new LobbyPages(Clock.system(), page -> {
            int generation = calls.incrementAndGet();
            if (generation == 1) {
                reading.complete(null);
                release.orTimeout(4, TimeUnit.SECONDS).join();
            }
            return new byte[] {(byte)page.after(), (byte)generation};
        }, results::put)) {
            assertThat(pages.submit(new LobbyPages.Page(0, ""), "first")).isTrue();
            reading.get(3, TimeUnit.SECONDS);
            try {
                for (int i = 0; i < 100; i++) assertThat(pages.submit(new LobbyPages.Page(0, ""), Integer.toString(i))).isTrue();
                assertThat(pages.submit(new LobbyPages.Page(50, ""), "second-page")).isTrue();
                pages.stopAccepting();
                assertThat(pages.submit(new LobbyPages.Page(50, ""), "closed")).isFalse();
            } finally {
                release.complete(null);
            }
        }
        assertThat(calls.get()).isEqualTo(3);
        assertThat(results).hasSize(102);
        assertThat(results.get("first")).containsExactly(0, 1);
        // Khóa 50 đã sẵn sàng nên được phục vụ trước lượt kế tiếp của khóa 0.
        assertThat(results.get("second-page")).containsExactly(50, 2);
        for (int i = 0; i < 100; i++) assertThat(results.get(Integer.toString(i))).containsExactly(0, 3);
    }

    @Test
    void expiredWaiterDoesNotDenyAFreshOneAndCapacityCountsInFlight() throws Exception {
        var now = new AtomicLong();
        var clock = new Clock() {
            public long millis() { return 0; }
            public long nanos() { return now.get(); }
        };
        var reading = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var results = new ConcurrentHashMap<String, byte[]>();
        try (var pages = new LobbyPages(clock, page -> {
            if (page.after() == 50) {
                reading.complete(null);
                release.orTimeout(4, TimeUnit.SECONDS).join();
            }
            return new byte[] {42};
        }, results::put)) {
            pages.submit(new LobbyPages.Page(50, ""), "active");
            reading.get(3, TimeUnit.SECONDS);
            try {
                pages.submit(new LobbyPages.Page(0, ""), "old");
                now.set(1_000_000_000L);
                for (int i = 0; i < 510; i++) assertThat(pages.submit(new LobbyPages.Page(0, ""), Integer.toString(i))).isTrue();
                assertThat(pages.submit(new LobbyPages.Page(0, ""), "extra")).isFalse();
            } finally {
                release.complete(null);
            }
        }
        assertThat(results).hasSize(512);
        assertThat(results.get("active")).containsExactly(42);
        assertThat(results.get("old")).isNotEqualTo(new byte[] {42});
        assertThat(results.get("509")).containsExactly(42);
    }
}
