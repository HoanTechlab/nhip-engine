import { create } from "@bufbuild/protobuf";
import type { Connection, HostedRoom } from "@bzn/net";
import { RoomViewSchema, VoiceAccessSchema, VoiceKind } from "@bzn/protocol";
import { afterEach, expect, it, vi } from "vitest";
import { type CallState, iceConfig, RoomCall } from "../src/index.js";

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

function setup() {
  const events = new Map<string, (data: unknown) => void>();
  const target = new EventTarget();
  vi.stubGlobal("window", Object.assign(target, { isSecureContext: true, setInterval, clearInterval }));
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
