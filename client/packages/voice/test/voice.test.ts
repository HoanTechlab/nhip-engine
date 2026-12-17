import { create } from "@bufbuild/protobuf";
import { type Connection, GatewayError, type HostedRoom } from "@bzn/net";
import { ErrorCode, RoomViewSchema, VoiceAccessSchema, VoiceKind } from "@bzn/protocol";
import { afterEach, expect, it, vi } from "vitest";
import { type CallState, checkMicrophone, iceConfig, RoomCall, tuneOpus } from "../src/index.js";

afterEach(() => vi.unstubAllGlobals());
it("chỉ cho phép kết nối trực tiếp trong môi trường cục bộ được bật rõ ràng", () => {
  const local = create(VoiceAccessSchema, { localOnly: true });
  expect(() => iceConfig(local, false)).toThrow();
  expect(iceConfig(local, true)).toEqual({ iceServers: [] });
  const grant = create(VoiceAccessSchema, { username: "u", credential: "c", urls: ["turn:relay.example:3478"] });
  expect(iceConfig(grant, false)).toEqual({
    iceTransportPolicy: "relay",
    iceServers: [{ username: "u", credential: "c", urls: grant.urls }],
  });
});

it("chỉ xin cổng TURN qua UDP, thêm TCP/TLS khi được yêu cầu hoặc khi không có UDP", () => {
  const urls = ["turn:r.example:3478?transport=udp", "turn:r.example:3478?transport=tcp", "turns:r.example:443"];
  const grant = create(VoiceAccessSchema, { username: "u", credential: "c", urls });
  expect(iceConfig(grant, false).iceServers?.[0]?.urls).toEqual([urls[0]]);
  expect(iceConfig(grant, false, true).iceServers?.[0]?.urls).toEqual(urls);
  const tcp = create(VoiceAccessSchema, { username: "u", credential: "c", urls: urls.slice(1) });
  expect(iceConfig(tcp, false).iceServers?.[0]?.urls).toEqual(urls.slice(1));
});

it("bật DTX, FEC, một kênh và giới hạn bitrate cho Opus, giữ nguyên phần còn lại", () => {
  const sdp = [
    "v=0",
    "m=audio 9 UDP/TLS/RTP/SAVPF 111 63 0",
    "a=rtpmap:111 opus/48000/2",
    "a=fmtp:111 minptime=10;useinbandfec=1;stereo=1",
    "a=rtpmap:63 red/48000/2",
    "a=fmtp:63 111/111",
    "a=rtpmap:0 PCMU/8000",
    "",
  ].join("\r\n");
  const tuned = tuneOpus(sdp, 20_000);
  expect(tuned).toContain(
    "a=fmtp:111 minptime=10;useinbandfec=1;stereo=0;usedtx=1;sprop-stereo=0;maxaveragebitrate=20000",
  );
  expect(tuned).toContain("a=fmtp:63 111/111\r\n");
  expect(tuned.endsWith("\r\n")).toBe(true);
  expect(tuneOpus(tuned, 20_000)).toBe(tuned);
  const bare = tuneOpus("v=0\nm=audio 9 RTP/AVP 109\na=rtpmap:109 opus/48000/2\n");
  expect(bare).toContain("a=rtpmap:109 opus/48000/2\na=fmtp:109 usedtx=1;useinbandfec=1;stereo=0;sprop-stereo=0;");
  expect(tuneOpus("v=0\nm=audio 9 RTP/AVP 0\n")).toBe("v=0\nm=audio 9 RTP/AVP 0\n");
});

it("thử mic tại máy luôn tắt nguồn thu, phân biệt lỗi quyền và thiết bị", async () => {
  const track = { readyState: "live", stop: vi.fn() };
  const getUserMedia = vi
    .fn()
    .mockResolvedValueOnce({ getAudioTracks: () => [track], getTracks: () => [track] })
    .mockRejectedValueOnce(new DOMException("Từ chối", "NotAllowedError"));
  vi.stubGlobal("navigator", { mediaDevices: { getUserMedia } });
  expect(await checkMicrophone()).toBeUndefined();
  expect(track.stop).toHaveBeenCalledOnce();
  expect(await checkMicrophone()).toBe("mic-blocked");
});
function setup() {
  const events = new Map<string, (data: unknown) => void>();
  const target = new EventTarget();
  vi.stubGlobal(
    "window",
    Object.assign(target, { isSecureContext: true, setInterval, clearInterval, setTimeout, clearTimeout }),
  );
  vi.stubGlobal("location", { hostname: "127.0.0.1" });
  vi.stubGlobal("RTCPeerConnection", class {});
  const conn = {
    state: "ready",
    serverNow: Date.now,
    on: (event: string, callback: (data: unknown) => void) => {
      events.set(event, callback);
      return () => events.delete(event);
    },
  } as unknown as Connection;
  const grant = create(VoiceAccessSchema, { localOnly: true, players: [22n, 23n] });
  const signalVoice = vi.fn(async (_signal: { kind: VoiceKind }) => grant);
  const off = vi.fn();
  const room = { roomId: 7n, signalVoice, watchVoice: () => off } as unknown as HostedRoom;
  const view = create(RoomViewSchema, { roomId: 7n, membershipId: "m1", voicePlayers: [22n, 23n] });
  const state: CallState[] = [];
  const issue = vi.fn();
  const call = new RoomCall(conn, { allowLoopback: true, changed: (s) => state.push(s), issue });
  call.sync(room, 22n, view);
  return { call, room, view, signalVoice, off, state, events, issue, target };
}

it("chỉ hỏi mic khi được chọn và cuộc gọi vẫn còn quyền sau phản hồi", async () => {
  const { call, signalVoice, state, issue } = setup();
  const open = vi
    .fn()
    .mockRejectedValueOnce(new DOMException("Thiếu thiết bị", "NotFoundError"))
    .mockRejectedValueOnce(new DOMException("Mic bận", "NotReadableError"));
  vi.stubGlobal("navigator", { mediaDevices: { getUserMedia: open } });
  try {
    await call.join();
    expect(open).not.toHaveBeenCalled();
    call.hangup();
    const joining = call.join({ mic: true });
    call.hangup();
    await joining;
    expect(open).not.toHaveBeenCalled();
    await call.join({ mic: true });
    expect(open).toHaveBeenCalledTimes(1);
    expect(issue).toHaveBeenCalledWith("mic-missing");
    expect(state.at(-1)).toMatchObject({ phase: "joined", mic: false, requesting: false });
    await call.toggleMic();
    expect(issue).toHaveBeenCalledWith("mic-busy");
    call.hangup();
    signalVoice.mockRejectedValueOnce(new Error("Không vào được thoại"));
    await call.join({ mic: true });
    expect(open).toHaveBeenCalledTimes(2);
  } finally {
    call.dispose();
  }
});
it("thu hồi quyền ngay khi đổi lượt, từ chối phiên cũ và dọn bộ lắng nghe", async () => {
  const { call, room, view, signalVoice, off, state, events, issue } = setup();
  try {
    await call.join();
    expect(state.at(-1)).toMatchObject({ phase: "joined", mic: false });
    events.get("roomRemoved")?.({ room: 7n, membershipId: "cũ" });
    expect(state.at(-1)?.phase).toBe("joined");
    view.voicePlayers = [23n];
    call.sync(room, 22n, view);
    expect(issue).toHaveBeenCalledWith("removed");
    expect(state.at(-1)).toMatchObject({ phase: "idle", eligible: false });
    await call.join();
    expect(signalVoice.mock.calls.map(([s]) => s.kind)).toEqual([VoiceKind.JOIN, VoiceKind.PRESENCE, VoiceKind.LEAVE]);
    expect(off).toHaveBeenCalledOnce();
  } finally {
    call.dispose();
  }
  expect(events.size).toBe(0);
});

it.each(["roomRemoved", "state", "signedOut", "pagehide"])(
  "đóng mic dù người dùng cấp quyền sau khi rời cuộc gọi qua %s",
  async (how) => {
    const { call, target, events, state } = setup();
    const track = { stop: vi.fn() };
    let resolve!: (value: unknown) => void;
    const promise = new Promise<unknown>((res) => {
      resolve = res;
    });
    const media = { promise, resolve };
    vi.stubGlobal("navigator", { mediaDevices: { getUserMedia: () => media.promise } });
    try {
      await call.join();
      const request = call.toggleMic();
      expect(state.at(-1)?.requesting).toBe(true);
      if (how === "pagehide") target.dispatchEvent(new Event(how));
      else events.get(how)?.({ room: 7n, membershipId: "m1", state: "reconnecting" });
      media.resolve({ getAudioTracks: () => [track], getTracks: () => [track] });
      await request;
      expect(track.stop).toHaveBeenCalledOnce();
      expect(state.at(-1)).toMatchObject({ phase: "idle", mic: false, requesting: false });
    } finally {
      call.dispose();
    }
  },
);

it("lỗi tạm thời của nhịp hiện diện không cắt cuộc gọi, lỗi quyền thì dừng ngay", async () => {
  vi.useFakeTimers();
  const { call, signalVoice, state, issue } = setup();
  try {
    await call.join();
    await vi.advanceTimersByTimeAsync(0);
    const busy = new GatewayError(ErrorCode.UNAVAILABLE, "bận", 0, 0, { retryable: true });
    signalVoice.mockRejectedValueOnce(busy).mockRejectedValueOnce(busy);
    await vi.advanceTimersByTimeAsync(25_000);
    expect(state.at(-1)?.phase).toBe("joined");
    await vi.advanceTimersByTimeAsync(5_000);
    expect(state.at(-1)?.phase).toBe("joined");
    expect(issue).not.toHaveBeenCalled();
    signalVoice.mockRejectedValueOnce(
      new GatewayError(ErrorCode.PERMISSION_DENIED, "mất quyền", 0, 0, { retryable: false }),
    );
    await vi.advanceTimersByTimeAsync(25_000);
    expect(issue).toHaveBeenCalledWith("permission");
    expect(state.at(-1)?.phase).toBe("idle");
  } finally {
    call.dispose();
    vi.useRealTimers();
  }
});

it("báo hiện diện thưa và xin lại quyền TURN khi đã dùng ba phần tư thời hạn", async () => {
  vi.useFakeTimers();
  const { call, signalVoice } = setup();
  signalVoice.mockImplementation(async () =>
    create(VoiceAccessSchema, { localOnly: true, players: [22n, 23n], ttlSeconds: 120 }),
  );
  try {
    await call.join();
    await vi.advanceTimersByTimeAsync(0);
    const kinds = () => signalVoice.mock.calls.map(([s]) => s.kind);
    expect(kinds()).toEqual([VoiceKind.JOIN, VoiceKind.PRESENCE]);
    await vi.advanceTimersByTimeAsync(75_000);
    expect(kinds()).toEqual([
      VoiceKind.JOIN,
      VoiceKind.PRESENCE,
      VoiceKind.PRESENCE,
      VoiceKind.PRESENCE,
      VoiceKind.PRESENCE,
    ]);
    await vi.advanceTimersByTimeAsync(25_000);
    expect(kinds().at(-1)).toBe(VoiceKind.JOIN);
    await vi.advanceTimersByTimeAsync(25_000);
    expect(kinds().at(-1)).toBe(VoiceKind.PRESENCE);
  } finally {
    call.dispose();
    vi.useRealTimers();
  }
});
