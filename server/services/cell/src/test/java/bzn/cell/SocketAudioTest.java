package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import bzn.protocol.client.v1alpha1.VoiceAccess;
import bzn.protocol.client.v1alpha1.VoiceKind;
import bzn.protocol.client.v1alpha1.VoiceSignal;
import com.google.protobuf.ByteString;
import java.util.List;
import java.util.StringJoiner;
import org.junit.jupiter.api.Test;

final class SocketAudioTest {
    private final SocketAudio session = new SocketAudio();
    private final List<RoomVoice.Member> seats = List.of(new RoomVoice.Member(1, "one", "one"),
            new RoomVoice.Member(2, "two", "two"), new RoomVoice.Member(3, "three", "three"));
    private static final String CALL = "0194ee3a-f153-7bb5-8111-0a7a276dafb5";
    private final VoiceSignal join = VoiceSignal.newBuilder().setCallId(CALL).setKind(VoiceKind.VOICE_KIND_JOIN).build();
    private final VoiceSignal audio = join.toBuilder().setKind(VoiceKind.VOICE_KIND_AUDIO)
            .setAudio(ByteString.copyFrom(new byte[SocketAudio.FRAME_BYTES])).build();

    private String send(long user, VoiceSignal signal, long now, List<RoomVoice.Member> eligible) {
        var recipients = new StringJoiner(",");
        boolean result = session.route(user, signal, eligible, now, VoiceAccess.newBuilder(), recipients);
        return result ? recipients.toString() : "denied";
    }

    @Test void onlyLiveParticipantsReceiveFrames() {
        assertThat(send(1, audio, 0, seats)).isEqualTo("denied");
        assertThat(send(1, join, 1, seats)).isEmpty();
        assertThat(send(1, audio, 2, seats)).isEmpty();
        assertThat(send(2, join.toBuilder().setMuted(true).build(), 3, seats)).isEqualTo("one");
        assertThat(send(1, audio, 4, seats)).isEqualTo("two");
        assertThat(send(2, audio, 5, seats)).isEqualTo("denied");
        assertThat(send(1, audio.toBuilder().setCallId("cũ").build(), 6, seats)).isEqualTo("denied");
        assertThat(send(2, join.toBuilder().setKind(VoiceKind.VOICE_KIND_LEAVE).build(), 7, seats)).isEqualTo("one");
        assertThat(send(1, audio, 8, seats)).isEmpty();
        assertThat(send(2, join, 9, seats)).isEqualTo("one");
        assertThat(send(1, audio, 10, seats.subList(0, 1))).isEmpty();
        assertThat(send(1, audio, 11, seats)).isEmpty();
        assertThat(send(2, join, 12, seats)).isEqualTo("one");
        var replaced = List.of(seats.getFirst(), new RoomVoice.Member(2, "other", "other"));
        assertThat(send(1, audio, 13, replaced)).isEmpty();
        assertThat(send(1, audio, SocketAudio.EXPIRE_MS + 2, seats)).isEqualTo("denied");
    }

    @Test void rejectsMalformedOrDisguisedAudio() {
        assertThat(RoomVoice.directed(audio, 1, false)).isFalse();
        for (var msg : List.of(audio.toBuilder().clearAudio(), audio.toBuilder().setPeer(2),
                audio.toBuilder().setKind(VoiceKind.VOICE_KIND_PRESENCE), audio.toBuilder().setMuted(true),
                audio.toBuilder().setSdp("tùy ý"))) {
            assertThatIllegalArgumentException().isThrownBy(() -> RoomVoice.directed(msg.build(), 1, false));
        }
    }
}
