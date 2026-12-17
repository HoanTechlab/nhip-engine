package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import bzn.protocol.client.v1alpha1.VoiceAccess;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class CloudflareTurnTest {
    private static final String VALID = """
            {"iceServers":[{"urls":["stun:stun.example"]},
                {"urls":["turn:turn.cloudflare.com:3478?transport=udp","turn:untrusted.example:443",
                "turns:turn.cloudflare.com:443?transport=tcp","turn:turn.cloudflare.com:80?transport=tcp"],
                "username":"short-name","credential":"temporary"}]}
            """;

    @Test void scopeCacheToPlayerAndRenewBeforeExpiry() {
        var calls = new AtomicInteger();
        try (var relay = new CloudflareTurn(() -> VALID.replace("short-name", "p" + calls.incrementAndGet()))) {
            var grant = VoiceAccess.newBuilder();
            assertThat(relay.grant(grant, 1000, 1)).isTrue();
            assertThat(grant.getUrlsList()).containsExactly("turn:turn.cloudflare.com:3478?transport=udp",
                    "turns:turn.cloudflare.com:443?transport=tcp");
            assertThat(grant.getCredential()).isEqualTo("temporary");
            assertThat(grant.getLocalOnly()).isFalse();
            assertThat(grant.getTtlSeconds()).isEqualTo(600);
            assertThat(relay.grant(grant.clear(), 31_000, 1)).isTrue();
            assertThat(grant.getUsername()).isEqualTo("p1");
            assertThat(grant.getTtlSeconds()).isEqualTo(570);
            assertThat(relay.grant(grant.clear(), 31_000, 2)).isTrue();
            assertThat(grant.getUsername()).isEqualTo("p2");
            assertThat(relay.grant(grant.clear(), 451_000, 1)).isTrue();
            assertThat(grant.getUsername()).isEqualTo("p3");
            assertThat(calls.get()).isEqualTo(3);
        }
    }

    @Test void onlyTrustedRelaysAndNoDirectFallbackOnOutage() {
        assertThatIllegalArgumentException().isThrownBy(() -> new CloudflareTurn(List.of("bad/key", "x".repeat(32))));
        var calls = new AtomicInteger();
        try (var relay = new CloudflareTurn(() -> calls.incrementAndGet() == 1
                ? VALID.replace("turn.cloudflare.com", "bad.example") : VALID)) {
            var grant = VoiceAccess.newBuilder();
            assertThat(relay.grant(grant, 5000, 1)).isFalse();
            assertThat(relay.grant(grant, 6000, 2)).isFalse();
            assertThat(grant.build()).isEqualTo(VoiceAccess.getDefaultInstance());
            assertThat(calls.get()).isEqualTo(1);
            assertThat(relay.grant(grant, 11_000, 2)).isTrue();
        }
    }
}
