package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import bzn.protocol.client.v1alpha1.VoiceAccess;
import bzn.protocol.client.v1alpha1.VoiceKind;
import bzn.protocol.client.v1alpha1.VoiceSignal;
import org.junit.jupiter.api.Test;

final class RoomVoiceTest {
    @Test void turnCredentialsExpireAndRequireRelay() {
        var grant = VoiceAccess.newBuilder();
        var relay = new VoiceRelay("turn:relay.example:3478,turns:relay.example:443?transport=tcp",
                "abcdefghijklmnopqrstuvwxyz123456");
        relay.grant(grant, 1_700_000_000_000L, 22);
        assertThat(grant.getUsername()).isEqualTo("1700003600:22");
        assertThat(grant.getCredential()).isEqualTo("UfJqBZ/bARXGUpx9RLYRogukKvA=");
        assertThat(grant.getUrlsCount()).isEqualTo(2);
        assertThat(grant.getLocalOnly()).isFalse();
        assertThat(grant.getTtlSeconds()).isEqualTo(3600);
        assertThatIllegalArgumentException().isThrownBy(() -> new VoiceRelay("stun:open.example", "0".repeat(32)));
        assertThatIllegalArgumentException().isThrownBy(() -> new VoiceRelay("turn:relay.example", ""));
        var shortGrant = VoiceAccess.newBuilder();
        new VoiceRelay("turn:relay.example", "0".repeat(32), 120).grant(shortGrant, 1_700_000_000_000L, 22);
        assertThat(shortGrant.getUsername()).isEqualTo("1700000120:22");
        assertThat(shortGrant.getTtlSeconds()).isEqualTo(120);
        assertThatIllegalArgumentException().isThrownBy(() -> new VoiceRelay("turn:relay.example", "0".repeat(32), 30));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new VoiceRelay("turn:relay.example", "0".repeat(32), 86_401));
    }

    @Test void restartFlagOnlyOnOffers() {
        var msg = VoiceSignal.newBuilder().setKind(VoiceKind.VOICE_KIND_PRESENCE).setRestart(true)
                .setCallId("0194ee3a-f153-7bb5-8111-0a7a276dafb5");
        assertThatIllegalArgumentException().isThrownBy(() -> RoomVoice.directed(msg.build(), 1, false));
        String sdp = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n"
                + "a=candidate:1 1 udp 1 127.0.0.1 1234 typ relay generation 0\r\n";
        msg.setKind(VoiceKind.VOICE_KIND_OFFER).setPeer(2).setPeerCallId("0194ee3a-f153-7bb5-8111-0a7a276dafb6")
                .setExchangeId("0194ee3a-f153-7bb5-8111-0a7a276dafb7").setSdp(sdp);
        assertThat(RoomVoice.directed(msg.build(), 1, false)).isTrue();
        msg.setKind(VoiceKind.VOICE_KIND_ANSWER);
        assertThatIllegalArgumentException().isThrownBy(() -> RoomVoice.directed(msg.build(), 1, false));
    }

    @Test void signalBudgetRefillsPerUser() {
        var voice = new RoomVoice(java.util.Map.of(), bzn.core.time.Clock.system(), true);
        for (int i = 0; i < RoomVoice.BURST; i++) assertThat(voice.admit(22, 1_000)).isTrue();
        assertThat(voice.admit(22, 1_000)).isFalse();
        assertThat(voice.admit(23, 1_000)).isTrue();
        assertThat(voice.admit(22, 1_200)).isFalse();
        assertThat(voice.admit(22, 1_300)).isTrue();
        assertThat(voice.admit(22, 1_300)).isFalse();
    }

    @Test void onlyAudioAndOnlyForTheIntendedCall() {
        var msg = VoiceSignal.newBuilder().setKind(VoiceKind.VOICE_KIND_JOIN)
                .setCallId("0194ee3a-f153-7bb5-8111-0a7a276dafb5");
        assertThat(RoomVoice.directed(msg.build(), 1, false)).isFalse();
        msg.setPeer(2);
        assertThatIllegalArgumentException().isThrownBy(() -> RoomVoice.directed(msg.build(), 1, false));
        msg.setKind(VoiceKind.VOICE_KIND_OFFER).setPeerCallId("0194ee3a-f153-7bb5-8111-0a7a276dafb6")
                .setExchangeId("0194ee3a-f153-7bb5-8111-0a7a276dafb7");
        String sdp = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n";
        msg.setSdp(sdp + "a=candidate:1 1 udp 1 127.0.0.1 1234 typ host generation 0\r\n");
        assertThat(RoomVoice.directed(msg.build(), 1, true)).isTrue();
        assertThatIllegalArgumentException().isThrownBy(() -> RoomVoice.directed(msg.build(), 1, false));
        msg.setSdp(sdp + "m=video 9 UDP/TLS/RTP/SAVPF 96\r\n");
        assertThatIllegalArgumentException().isThrownBy(() -> RoomVoice.directed(msg.build(), 1, true));
        msg.setSdp(sdp + "a=candidate:1 1 udp 1 127.0.0.1 1234 typ relay generation 0\r\n");
        assertThat(RoomVoice.directed(msg.build(), 1, false)).isTrue();
        assertThatIllegalArgumentException().isThrownBy(() -> RoomVoice.directed(msg.build(), 2, false));
    }
}
