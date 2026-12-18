package bzn.cell;

import bzn.protocol.client.v1alpha1.VoiceAccess;
import bzn.protocol.client.v1alpha1.VoiceKind;
import bzn.protocol.client.v1alpha1.VoiceSignal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Một phòng trên một nút. Chỉ giữ mã tham gia và trạng thái, không giữ âm thanh.
 * Mỗi khung được đối chiếu với danh sách ghế có quyền mới đọc từ cơ sở dữ liệu.
 */
final class SocketAudio {
    static final int FRAME_BYTES = 643;
    static final long EXPIRE_MS = 75_000;
    private record Listener(String audience, String call, boolean muted, long until) {}
    private final Map<Long, Listener> calls = new HashMap<>();

    synchronized boolean route(long user, VoiceSignal input, List<RoomVoice.Member> eligible, long now,
                              VoiceAccess.Builder access, StringJoiner recipients) {
        var me = eligible.stream().filter(m -> m.id() == user).findFirst().orElseThrow();
        calls.entrySet().removeIf(e -> e.getValue().until() <= now || eligible.stream().noneMatch(
                m -> m.id() == e.getKey() && m.audience().equals(e.getValue().audience())));
        var current = calls.get(user);
        var kind = input.getKind();
        if (kind != VoiceKind.VOICE_KIND_JOIN &&
                (current == null || !current.call().equals(input.getCallId()))) return false;
        switch (kind) {
            case VOICE_KIND_JOIN, VOICE_KIND_PRESENCE ->
                    calls.put(user, new Listener(me.audience(), input.getCallId(), input.getMuted(), now + EXPIRE_MS));
            case VOICE_KIND_LEAVE -> calls.remove(user);
            case VOICE_KIND_AUDIO -> {
                if (current.muted()) return false;
            }
            default -> { return false; }
        }
        access.setSocketAudio(true);
        for (var member : eligible) {
            if (member.id() == user) continue;
            var listener = calls.get(member.id());
            if (listener == null) continue;
            recipients.add(member.audience());
            if (kind == VoiceKind.VOICE_KIND_JOIN || kind == VoiceKind.VOICE_KIND_PRESENCE) {
                access.addParticipantsBuilder().setKind(VoiceKind.VOICE_KIND_PRESENCE).setPeer(member.id())
                        .setCallId(listener.call()).setMuted(listener.muted());
            }
        }
        return true;
    }
}
