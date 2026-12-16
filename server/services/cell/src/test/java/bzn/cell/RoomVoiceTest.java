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
        assertThatIllegalArgumentException().isThrownBy(() -> new VoiceRelay("stun:open.example", "0".repeat(32)));
        assertThatIllegalArgumentException().isThrownBy(() -> new VoiceRelay("turn:relay.example", ""));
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
