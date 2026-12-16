import { type Connection, createActionId, GatewayError, type HostedRoom } from "@bzn/net";
import { ErrorCode, VoiceKind as Kind, type RoomView, type VoiceAccess, type VoiceSignal } from "@bzn/protocol";

export type VoiceIssue = "permission" | "unavailable" | "mic-blocked" | "device" | "removed";
export interface CallState {
  supported: boolean;
  eligible: boolean;
  me: bigint;
  phase: "idle" | "joining" | "joined";
  requesting: boolean;
  mic: boolean;
  quiet: boolean;
  blocked: boolean;
  retry: boolean;
  peers: { id: bigint; muted: boolean; silent: boolean; connected: boolean }[];
}
interface Options {
  allowLoopback?: boolean;
  audioContainer?: HTMLElement;
  changed: (state: CallState) => void;
  issue: (issue: VoiceIssue) => void;
}
export function iceConfig(access: VoiceAccess, loopback: boolean): RTCConfiguration {
  if (loopback && access.localOnly) return { iceServers: [] };
  if (!access.urls.length || !access.username || !access.credential) throw new Error("Thiếu máy chuyển tiếp thoại");
  return {
    iceTransportPolicy: "relay",
    iceServers: [{ urls: access.urls, username: access.username, credential: access.credential }],
  };
}

type Peer = {
  id: bigint;
  call: string;
  exchange: string;
  pc: RTCPeerConnection;
  sound: HTMLAudioElement;
  muted: boolean;
  blocked: boolean;
  created: number;
  seen: number;
  sender?: RTCRtpSender;
};

async function localSdp(pc: RTCPeerConnection, type: "offer" | "answer") {
  await pc.setLocalDescription(type === "offer" ? await pc.createOffer() : await pc.createAnswer());
  // Gộp ứng viên ICE vào một lần gửi, tránh dồn nhiều lệnh khi cả phòng vào thoại cùng lúc.
  if (pc.iceGatheringState !== "complete")
    await new Promise<void>((resolve) => {
      const finish = () => {
        window.clearTimeout(timer);
        pc.removeEventListener("icegatheringstatechange", check);
        resolve();
      };
      const check = () => {
        if (pc.iceGatheringState === "complete") finish();
      };
      const timer = window.setTimeout(finish, 3500);
      pc.addEventListener("icegatheringstatechange", check);
      check();
    });
  const sdp = pc.localDescription?.sdp;
  if (!sdp?.includes("a=candidate:")) throw new Error("Chưa có đường truyền thoại");
  return sdp;
}

const enabled = () => typeof RTCPeerConnection !== "undefined" && window.isSecureContext;
const heartbeat = 6000;

export class RoomCall {
  private readonly disposeListeners: (() => void)[];
  private membership = "";
  private readonly peers = new Map<bigint, Peer>();
  private readonly silenced = new Set<bigint>();
  private me = 0n;
  private room: HostedRoom | undefined;
  private members: bigint[] = [];
  private call = "";
  private started = 0;
  private ice: RTCConfiguration | undefined;
  private stopWatching: (() => void) | undefined;
  private timer: number | undefined;
  private track: MediaStreamTrack | undefined;
  private requesting = false;
  private quiet = false;
  private retry = false;

  constructor(
    private conn: Connection,
    private options: Options,
  ) {
    const leave = () => this.hangup();
    window.addEventListener("pagehide", leave);
    this.disposeListeners = [
      () => window.removeEventListener("pagehide", leave),
      conn.on("state", ({ state }) => {
        if (state !== "ready") this.clear();
      }),
      conn.on("roomRemoved", (e) => {
        if (e.room === this.room?.roomId && e.membershipId === this.membership) this.clear();
      }),
      conn.on("authenticated", ({ userId }) => {
        if (this.me && userId !== this.me) this.clear();
      }),
      conn.on("signedOut", () => this.clear()),
    ];
  }
  dispose() {
    this.clear();
    for (const off of this.disposeListeners.splice(0)) off();
  }
  toggleSound() {
    this.quiet = this.blocked() ? false : !this.quiet;
    for (const p of this.peers.values()) void this.play(p);
    this.paint();
  }
  silence(id: bigint) {
    const p = this.peers.get(id);
    if (!p) return;
    if (this.silenced.has(id)) this.silenced.delete(id);
    else this.silenced.add(id);
    void this.play(p);
    this.paint();
  }
  /** Gọi khi nhận trạng thái mới của phòng, kể cả sau khi nối lại. */
  sync(room: HostedRoom, me: bigint, view: RoomView) {
    const members = view.voicePlayers.map(BigInt);
    if (
      !this.disposeListeners.length ||
      this.conn.state !== "ready" ||
      BigInt(view.roomId) !== room.roomId ||
      !view.membershipId ||
      !members.includes(me) ||
      members.length > 8
    ) {
      if (this.call) this.options.issue("removed");
      this.clear();
      return;
    }
    if (room.roomId !== this.room?.roomId || this.membership !== view.membershipId || me !== this.me) this.clear();
    this.room = room;
    this.membership = view.membershipId;
    this.me = me;
    this.members = members;
    this.prune(members);
    this.paint();
  }
  clear() {
    this.hangup();
    this.room = undefined;
    this.membership = "";
    this.members = [];
    this.paint();
    this.silenced.clear();
  }
  hangup() {
    const callId = this.call;
    this.call = "";
    this.ice = undefined;
    window.clearInterval(this.timer);
    this.stopWatching?.();
    this.stopWatching = undefined;
    this.track?.stop();
    this.track = undefined;
    this.requesting = this.quiet = this.retry = false;
    for (const p of this.peers.values()) this.drop(p);
    if (callId && this.conn.state === "ready")
      void this.room?.signalVoice({ kind: Kind.LEAVE, callId }).catch(() => {});
    this.paint();
  }
  private nonce() {
    return createActionId(this.conn.serverNow());
  }
  async join() {
    const room = this.room;
    if (!room || this.call || !enabled()) return;
    this.call = this.nonce();
    this.started = performance.now();
    this.stopWatching = room.watchVoice((event) => {
      if (this.ice && this.members.includes(event.peer) && event.peer !== this.me) void this.receive(event);
    });
    this.paint();
    await this.pulse(true);
  }
  private async pulse(join = false) {
    const callId = this.call;
    const room = this.room;
    if (!room || !callId) return;
    // Cấp lại quyền TURN trước hạn. Không tự bật lại mic sau khi mất kết nối.
    const renew = !join && performance.now() - this.started > 45 * 60_000;
    try {
      const access = await room.signalVoice({
        kind: join || renew ? Kind.JOIN : Kind.PRESENCE,
        callId,
        muted: !this.track,
      });
      if (callId !== this.call) return;
      if (join || renew) {
        this.ice = iceConfig(access, this.options.allowLoopback === true && location.hostname === "127.0.0.1");
        this.started = performance.now();
        if (renew) for (const p of this.peers.values()) this.drop(p);
        else {
          this.timer = window.setInterval(() => void this.pulse(), heartbeat);
          // Hai người có thể cùng vào thoại trước khi nhận được cấu hình.
          void this.pulse();
        }
      }
      this.prune(access.players);
      this.paint();
    } catch (e) {
      if (callId !== this.call) return;
      this.hangup();
      this.options.issue(
        e instanceof GatewayError && e.code === ErrorCode.PERMISSION_DENIED ? "permission" : "unavailable",
      );
    }
  }
  private prune(ids: bigint[]) {
    const now = performance.now();
    for (const p of this.peers.values()) {
      if (!ids.includes(p.id) || now - p.seen > heartbeat * 3) this.drop(p);
      else if (p.pc.connectionState !== "connected" && now - p.created > 15000) {
        this.retry = true;
        this.drop(p);
      }
    }
  }
  async toggleMic() {
    const callId = this.call;
    if (!this.ice || this.requesting) return;
    if (this.track) {
      this.mute();
      return;
    }
    this.requesting = true;
    this.paint();
    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
        video: false,
      });
      const track = stream.getAudioTracks()[0];
      if (!track || callId !== this.call) {
        for (const t of stream.getTracks()) t.stop();
        return;
      }
      this.track = track;
      track.onended = () => {
        if (this.track === track) this.mute();
      };
      await Promise.all([...this.peers.values()].map((p) => this.attach(p)));
      if (callId === this.call) void this.pulse();
    } catch (e) {
      if (callId === this.call)
        this.options.issue(e instanceof DOMException && e.name === "NotAllowedError" ? "mic-blocked" : "device");
    } finally {
      if (callId === this.call) {
        this.requesting = false;
        this.paint();
      }
    }
  }
  private mute() {
    this.track?.stop();
    this.track = undefined;
    for (const p of this.peers.values()) void this.attach(p);
    this.paint();
    void this.pulse();
  }
  private async attach(p: Peer) {
    try {
      await p.sender?.replaceTrack(this.track ?? null);
    } catch {
      this.drop(p);
    }
  }
  // Mỗi cặp chỉ có một phía tạo đề nghị. Mã cuộc gọi và mã lần thương lượng chặn phản hồi cũ.
  private async receive(e: VoiceSignal) {
    const { peer: id, callId: call, kind } = e;
    let p = this.peers.get(id);
    if (kind === Kind.LEAVE) {
      if (p?.call === call) this.drop(p);
      return;
    }
    const hello = kind === Kind.JOIN || kind === Kind.PRESENCE;
    if (!hello && e.peerCallId !== this.call) return;
    if (kind === Kind.OFFER && id >= this.me) return;
    if (
      kind === Kind.ANSWER &&
      (!p || p.call !== call || p.exchange !== e.exchangeId || p.pc.signalingState !== "have-local-offer")
    )
      return;
    if (p && (p.call !== call || (kind === Kind.OFFER && p.exchange !== e.exchangeId))) {
      this.drop(p);
      p = undefined;
    }
    if (p) {
      p.seen = performance.now();
      p.muted = e.muted;
      this.paint();
      if (kind !== Kind.ANSWER) return;
      try {
        await p.pc.setRemoteDescription({ type: "answer", sdp: e.sdp });
      } catch {
        this.drop(p);
      }
      return;
    }
    if (id < this.me && hello) {
      if (kind === Kind.JOIN) void this.pulse();
      return;
    }
    if (!this.ice || !this.room) return;
    const next: Peer = {
      id,
      call,
      exchange: hello ? this.nonce() : e.exchangeId,
      pc: new RTCPeerConnection(this.ice),
      sound: document.createElement("audio"),
      muted: e.muted,
      blocked: false,
      created: performance.now(),
      seen: performance.now(),
    };
    this.peers.set(id, next);
    const { pc, sound } = next;
    sound.dataset.peer = String(id);
    sound.autoplay = false;
    this.options.audioContainer?.append(sound);
    pc.ontrack = ({ track }) => {
      if (this.peers.get(id) !== next) return;
      sound.srcObject = new MediaStream([track]);
      void this.play(next);
    };
    pc.onconnectionstatechange = () => {
      if (this.peers.get(id) !== next) return;
      if (pc.connectionState === "failed") {
        this.retry = true;
        this.drop(next);
      } else {
        if (pc.connectionState === "connected") this.retry = false;
        this.paint();
      }
    };
    this.paint();
    try {
      if (!hello) await pc.setRemoteDescription({ type: "offer", sdp: e.sdp });
      const channel = hello ? pc.addTransceiver("audio", { direction: "sendrecv" }) : pc.getTransceivers()[0];
      if (!channel) throw new Error("Thiếu kênh tiếng");
      channel.direction = "sendrecv";
      next.sender = channel.sender;
      await this.attach(next);
      if (this.peers.get(id) !== next) return;
      const sdp = await localSdp(pc, hello ? "offer" : "answer");
      if (this.peers.get(id) !== next) return;
      await this.room.signalVoice({
        kind: hello ? Kind.OFFER : Kind.ANSWER,
        callId: this.call,
        peer: id,
        peerCallId: call,
        exchangeId: next.exchange,
        sdp,
        muted: !this.track,
      });
    } catch {
      if (this.peers.get(id) === next) {
        this.retry = true;
        this.drop(next);
      }
    }
  }
  private drop(p: Peer) {
    if (this.peers.get(p.id) !== p) return;
    this.peers.delete(p.id);
    p.pc.close();
    p.sound.pause();
    p.sound.srcObject = null;
    p.sound.remove();
    this.paint();
  }
  private blocked() {
    return [...this.peers.values()].some((p) => p.blocked);
  }
  private async play(p: Peer) {
    p.sound.muted = this.quiet || this.silenced.has(p.id);
    if (!p.sound.srcObject) return;
    try {
      await p.sound.play();
      p.blocked = false;
    } catch {
      p.blocked = true;
    }
    this.paint();
  }
  private paint() {
    this.options.changed({
      me: this.me,
      supported: enabled(),
      eligible: !!this.room,
      phase: this.ice ? "joined" : this.call ? "joining" : "idle",
      mic: !!this.track,
      requesting: this.requesting,
      quiet: this.quiet,
      blocked: this.blocked(),
      retry: this.retry,
      peers: [...this.peers.values()].map((p) => ({
        id: p.id,
        muted: p.muted,
        silent: this.silenced.has(p.id),
        connected: p.pc.connectionState === "connected",
      })),
    });
  }
}
