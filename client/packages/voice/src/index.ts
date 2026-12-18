import { type Connection, createActionId, GatewayError, type HostedRoom } from "@bzn/net";
import { ErrorCode, VoiceKind as Kind, type RoomView, type VoiceAccess, type VoiceSignal } from "@bzn/protocol";
import { SocketAudio } from "./socket-audio.js";

export type VoiceIssue =
  | "permission"
  | "unavailable"
  | "mic-blocked"
  | "mic-missing"
  | "mic-busy"
  | "device"
  | "disconnected"
  | "removed";
function microphoneIssue(e: unknown): VoiceIssue {
  const name = e instanceof DOMException ? e.name : "";
  if (name === "NotAllowedError" || name === "SecurityError") return "mic-blocked";
  if (name === "NotFoundError") return "mic-missing";
  if (name === "NotReadableError") return "mic-busy";
  return "device";
}
const openMicrophone = () =>
  navigator.mediaDevices.getUserMedia({
    audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
    video: false,
  });

/** Kiểm tra quyền và thiết bị theo yêu cầu, luôn đóng nguồn thu ngay cả khi đã rời trang. */
export async function checkMicrophone(): Promise<VoiceIssue | undefined> {
  try {
    const stream = await openMicrophone();
    try {
      return stream.getAudioTracks().some((t) => t.readyState === "live") ? undefined : "device";
    } finally {
      for (const track of stream.getTracks()) track.stop();
    }
  } catch (error) {
    return microphoneIssue(error);
  }
}

export interface CallState {
  supported: boolean;
  eligible: boolean;
  me: bigint;
  phase: "idle" | "joining" | "joined";
  requesting: boolean;
  mic: boolean;
  quiet: boolean;
  speaking: readonly bigint[];
  blocked: boolean;
  retry: boolean;
  peers: { id: bigint; muted: boolean; silent: boolean; connected: boolean }[];
}
interface Options {
  allowLoopback?: boolean;
  audioContainer?: HTMLElement;
  changed: (state: CallState) => void;
  issue: (issue: VoiceIssue) => void;
  /** Chu kỳ đối soát quyền với máy chủ, mặc định 25 giây. Thay đổi quyền vẫn đến ngay qua trạng thái phòng. */
  presenceMs?: number;
  /** Bitrate trung bình tối đa của Opus, mặc định 24 kbps. */
  bitrate?: number;
}

const viaTcp = (url: string) => url.startsWith("turns:") || /[?&]transport=tcp(&|$)/i.test(url);

/**
 * Chỉ dùng ứng viên chuyển tiếp. Mặc định chỉ xin cổng TURN qua UDP. TCP/TLS chỉ dùng khi mạng chặn UDP,
 * vì mỗi giao thức chiếm thêm một cổng trên máy chuyển tiếp cho mỗi kết nối.
 */
export function iceConfig(access: VoiceAccess, loopback: boolean, wide = false): RTCConfiguration {
  if (loopback && access.localOnly) return { iceServers: [] };
  if (!access.urls.length || !access.username || !access.credential) throw new Error("Thiếu máy chuyển tiếp thoại");
  const udp = access.urls.filter((url) => !viaTcp(url));
  return {
    iceTransportPolicy: "relay",
    iceServers: [
      { urls: wide || !udp.length ? access.urls : udp, username: access.username, credential: access.credential },
    ],
  };
}

const opusLine = /^a=rtpmap:(\d+) opus\/48000/i;
/**
 * Bật DTX (ngừng gửi khi im lặng), FEC trong băng, một kênh và giới hạn bitrate cho Opus. Áp cho cả mô tả của
 * mình và của bên kia, vì bộ mã hóa đọc tham số từ mô tả của bên nhận.
 */
export function tuneOpus(sdp: string, bitrate = 24_000): string {
  const eol = sdp.includes("\r\n") ? "\r\n" : "\n";
  const lines = sdp.split(eol);
  const types = new Set(lines.map((line) => opusLine.exec(line)?.[1]).filter((t): t is string => !!t));
  if (!types.size) return sdp;
  const wanted: [string, string][] = [
    ["usedtx", "1"],
    ["useinbandfec", "1"],
    ["stereo", "0"],
    ["sprop-stereo", "0"],
    ["maxaveragebitrate", String(Math.round(bitrate))],
  ];
  const merge = (params: string) => {
    const map = new Map<string, string>();
    for (const part of params.split(";")) {
      const item = part.trim();
      if (!item) continue;
      const at = item.indexOf("=");
      map.set(at < 0 ? item : item.slice(0, at), at < 0 ? "" : item.slice(at + 1));
    }
    for (const [key, value] of wanted) map.set(key, value);
    return [...map].map(([key, value]) => (value ? `${key}=${value}` : key)).join(";");
  };
  const tuned = new Set<string>();
  const out: string[] = [];
  for (const line of lines) {
    const fmtp = /^a=fmtp:(\d+) (.*)$/.exec(line);
    if (fmtp?.[1] && types.has(fmtp[1])) {
      tuned.add(fmtp[1]);
      out.push(`a=fmtp:${fmtp[1]} ${merge(fmtp[2] ?? "")}`);
    } else out.push(line);
  }
  return out
    .flatMap((line) => {
      const type = opusLine.exec(line)?.[1];
      return type && !tuned.has(type) ? [line, `a=fmtp:${type} ${merge("")}`] : [line];
    })
    .join(eol);
}

/** Không có ứng viên nào. Khi chỉ dùng UDP nghĩa là mạng chặn UDP tới máy chuyển tiếp. */
class NoRoute extends Error {}

interface Negotiation {
  quick: boolean;
  bitrate: number;
  restart?: boolean;
}
async function localSdp(pc: RTCPeerConnection, type: "offer" | "answer", how: Negotiation) {
  const made = type === "offer" ? await pc.createOffer({ iceRestart: how.restart === true }) : await pc.createAnswer();
  await pc.setLocalDescription({ type: made.type, sdp: tuneOpus(made.sdp ?? "", how.bitrate) });
  // Sau khi dò lại đường, trạng thái cũ có thể vẫn là "complete". Phải chờ ứng viên của lần dò mới.
  const fresh = how.restart === true;
  if (fresh || pc.iceGatheringState !== "complete")
    await new Promise<void>((resolve) => {
      let grace: number | undefined;
      let moving = !fresh;
      const finish = () => {
        window.clearTimeout(timer);
        window.clearTimeout(grace);
        pc.removeEventListener("icegatheringstatechange", check);
        pc.removeEventListener("icecandidate", found);
        resolve();
      };
      const check = () => {
        if (pc.iceGatheringState === "gathering") moving = true;
        else if (pc.iceGatheringState === "complete" && moving) finish();
      };
      // Gộp ứng viên vào một lần gửi. Chỉ dùng UDP thì một ứng viên chuyển tiếp là đủ, không chờ dò hết.
      const found = (e: RTCPeerConnectionIceEvent) => {
        if (!e.candidate?.candidate) return;
        moving = true;
        if (how.quick && grace === undefined) grace = window.setTimeout(finish, 120);
      };
      const timer = window.setTimeout(finish, 3500);
      pc.addEventListener("icegatheringstatechange", check);
      pc.addEventListener("icecandidate", found);
      check();
    });
  const sdp = pc.localDescription?.sdp;
  if (!sdp?.includes("a=candidate:")) throw new NoRoute("Chưa có đường truyền thoại");
  return sdp;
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
  /** Lần cấp quyền TURN mà kết nối đã dò đường theo. */
  epoch: number;
  /** Số lần dò lại đường liên tiếp chưa nối được. */
  repairs: number;
  /** Lúc bắt đầu lần thương lượng gần nhất. */
  since: number;
  repair?: number;
};

const enabled = () =>
  window.isSecureContext && (typeof RTCPeerConnection !== "undefined" || typeof AudioContext !== "undefined");
const renewShare = 0.75;
const connectLimit = 15_000;

export class RoomCall {
  private readonly disposeListeners: (() => void)[];
  private membership = "";
  private interrupted: { room: bigint; membership: string; callId: string } | undefined;
  private readonly peers = new Map<bigint, Peer>();
  private socket: SocketAudio | undefined;
  private context: AudioContext | undefined;
  private readonly silenced = new Set<bigint>();
  private readonly rebuild = new Map<bigint, { attempts: number; timer?: number }>();
  /** Tín hiệu của người chưa có trong danh sách quyền đã biết, chờ đối soát với máy chủ. */
  private readonly pending = new Map<bigint, VoiceSignal>();
  private me = 0n;
  private room: HostedRoom | undefined;
  private members: bigint[] = [];
  private call = "";
  private started = 0;
  private access: VoiceAccess | undefined;
  private ice: RTCConfiguration | undefined;
  private wide = false;
  private ttl = 3_600_000;
  private epoch = 0;
  private misses = 0;
  private asked = 0;
  private stopWatching: (() => void) | undefined;
  private timer: number | undefined;
  private retryTimer: number | undefined;
  private nudgeTimer: number | undefined;
  private track: MediaStreamTrack | undefined;
  private requesting = false;
  private quiet = false;
  private retry = false;
  private readonly presence: number;
  private readonly bitrate: number;

  constructor(
    private conn: Connection,
    private options: Options,
  ) {
    this.presence = Math.max(5_000, options.presenceMs ?? 25_000);
    this.bitrate = Math.min(64_000, Math.max(6_000, options.bitrate ?? 24_000));
    const leave = () => this.hangup();
    window.addEventListener("pagehide", leave);
    this.disposeListeners = [
      () => window.removeEventListener("pagehide", leave),
      conn.on("state", ({ state }) => {
        if (state === "ready") return;
        const dropped = state === "backoff" && !!this.room && !!this.call;
        if (dropped && this.room) {
          this.interrupted = { room: this.room.roomId, membership: this.membership, callId: this.call };
        }
        this.clear();
        if (dropped) this.options.issue("disconnected");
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
    this.socket?.sound(this.quiet);
    for (const p of this.peers.values()) void this.play(p);
    this.paint();
  }
  silence(id: bigint) {
    const p = this.peers.get(id);
    if (!p && !this.socket?.peers.some((peer) => peer.id === id)) return;
    if (this.silenced.has(id)) this.silenced.delete(id);
    else this.silenced.add(id);
    if (p) void this.play(p);
    this.socket?.sound(this.quiet);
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
      members.length > 12
    ) {
      if (this.call) this.options.issue("removed");
      this.clear();
      return;
    }
    if (room.roomId !== this.room?.roomId || this.membership !== view.membershipId || me !== this.me) this.clear();
    this.room = room;
    this.membership = view.membershipId;
    // Xóa lượt tham gia cũ ngay khi nối lại. Không tự bật lại nguồn thu.
    const old = this.interrupted;
    this.interrupted = undefined;
    if (old && old.room === room.roomId && old.membership === view.membershipId) {
      void room.signalVoice({ kind: Kind.LEAVE, callId: old.callId }).catch(() => {});
    }
    this.me = me;
    this.members = members;
    this.prune(members);
    this.flush();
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
    this.socket?.close();
    this.socket = undefined;
    void this.context?.close();
    this.context = undefined;
    this.ice = this.access = undefined;
    this.wide = false;
    this.epoch = this.misses = 0;
    window.clearInterval(this.timer);
    window.clearTimeout(this.retryTimer);
    window.clearTimeout(this.nudgeTimer);
    this.nudgeTimer = undefined;
    for (const r of this.rebuild.values()) window.clearTimeout(r.timer);
    this.rebuild.clear();
    this.pending.clear();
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
  /** Chỉ yêu cầu micro khi người chơi chọn nói và máy chủ đã chấp nhận cuộc gọi này. */
  async join(options: { mic?: boolean } = {}) {
    const room = this.room;
    if (!room || this.call || !enabled()) return;
    const callId = this.nonce();
    this.call = callId;
    // Mở ngõ phát trong chính thao tác chạm. Chưa xin mic khi máy chủ chưa cấp quyền.
    if (typeof AudioContext !== "undefined") {
      try {
        this.context = new AudioContext({ latencyHint: "interactive" });
        void this.context.resume().catch(() => {});
      } catch {
        /* WebRTC vẫn dùng được phần tử audio. */
      }
    }
    this.started = performance.now();
    this.stopWatching = room.watchVoice((event) => {
      if (this.socket) {
        if (event.peer !== this.me && this.members.includes(event.peer)) {
          this.socket.receive(event);
          if (event.kind !== Kind.AUDIO) this.paint();
        } else if (event.kind === Kind.JOIN) this.nudge();
        return;
      }
      if (!this.ice || event.peer === this.me) return;
      if (this.members.includes(event.peer)) void this.receive(event);
      else if (event.kind !== Kind.LEAVE) {
        // Máy chủ chỉ chuyển tín hiệu của ghế có quyền. Danh sách trong trạng thái phòng có thể chưa kịp cập nhật,
        // nên hỏi lại máy chủ ngay thay vì bỏ qua tới nhịp sau.
        this.pending.set(event.peer, event);
        this.nudge();
      }
    });
    this.paint();
    await this.pulse("join");
    if (options.mic && callId === this.call && (this.ice || this.socket) && !this.track) await this.toggleMic();
  }
  /**
   * Báo hiện diện và đối soát quyền. "join" xin quyền TURN lần đầu. "ask" chào lại để bên đề nghị dò lại đường.
   * Đã dùng ba phần tư thời hạn TURN thì xin quyền mới và dò lại đường trên kết nối đang có, không ngắt tiếng.
   */
  private async pulse(mode: "join" | "presence" | "ask" = "presence") {
    const callId = this.call;
    const room = this.room;
    if (!room || !callId) return;
    window.clearTimeout(this.retryTimer);
    const renew = mode !== "join" && !!this.ice && performance.now() - this.started > this.ttl * renewShare;
    const hello = mode !== "presence" || renew || this.awaitingRestart();
    if (hello && mode !== "join") this.asked = performance.now();
    try {
      const mic = this.track;
      const access = await room.signalVoice({ kind: hello ? Kind.JOIN : Kind.PRESENCE, callId, muted: !mic });
      if (callId !== this.call) return;
      this.misses = 0;
      // Danh sách quyền của máy chủ mới hơn trạng thái phòng đã đọc trước đó. Nguồn nào đến sau thì dùng nguồn đó.
      if (access.players.includes(this.me)) this.members = [...access.players];
      if (access.socketAudio) {
        if (!this.socket) {
          if (!this.context) throw new Error("Thiết bị không hỗ trợ âm thanh");
          this.socket = new SocketAudio(
            this.context,
            room,
            callId,
            this.me,
            this.silenced,
            () => {
              if (callId !== this.call) return;
              this.hangup();
              this.options.issue("permission");
            },
            () => this.paint(),
          );
          this.context = undefined;
          this.timer = window.setInterval(() => void this.pulse(), Math.min(25000, this.presence));
        }
        this.socket.sync(access.participants);
        if (mic && mic === this.track) this.socket.enable();
      } else if (hello) {
        void this.context?.close();
        this.context = undefined;
        this.grant(access, mode === "join", renew);
      }
      this.prune(access.players);
      this.flush();
      this.paint();
    } catch (e) {
      if (callId !== this.call) return;
      const denied = e instanceof GatewayError && e.code === ErrorCode.PERMISSION_DENIED;
      // Hết thời gian chờ, giới hạn tốc độ hay gateway bận là lỗi tạm thời. Thử lại trước khi dừng cuộc gọi.
      if (!denied && mode !== "join" && ++this.misses < 3) {
        this.retryTimer = window.setTimeout(() => void this.pulse(mode), 1500 * this.misses);
        return;
      }
      this.hangup();
      this.options.issue(denied ? "permission" : "unavailable");
    }
  }
  private flush() {
    for (const [id, event] of this.pending) {
      this.pending.delete(id);
      if (this.ice && this.members.includes(id)) void this.receive(event);
    }
  }
  /** Gộp nhiều lời chào gần nhau thành một lần báo hiện diện. */
  private nudge() {
    if (this.nudgeTimer !== undefined) return;
    this.nudgeTimer = window.setTimeout(() => {
      this.nudgeTimer = undefined;
      void this.pulse();
    }, 150);
  }
  private grant(access: VoiceAccess, first: boolean, renew: boolean) {
    this.access = access;
    this.ttl = Math.max(60, access.ttlSeconds || 3600) * 1000;
    this.ice = this.config();
    if (first) {
      this.started = performance.now();
      this.timer = window.setInterval(() => void this.pulse(), this.presence);
      // Hai người có thể cùng vào thoại trước khi nhận được cấu hình.
      void this.pulse();
      return;
    }
    if (renew) {
      this.started = performance.now();
      this.epoch++;
    }
    this.reconfigure();
    this.refresh();
  }
  private config() {
    if (!this.access) return undefined;
    return iceConfig(this.access, this.options.allowLoopback === true && location.hostname === "127.0.0.1", this.wide);
  }
  /** Chỉ UDP hoặc kết nối trực tiếp thử nghiệm thì dừng dò đường ngay khi có ứng viên đầu tiên. */
  private quick() {
    return (this.ice?.iceServers ?? []).every((server) => [server.urls].flat().every((url) => !viaTcp(url)));
  }
  private reconfigure() {
    if (!this.ice) return;
    for (const p of this.peers.values()) {
      try {
        p.pc.setConfiguration(this.ice);
      } catch {
        // Trình duyệt không nhận cấu hình mới thì giữ cấu hình cũ tới lần dựng lại kết nối.
      }
    }
  }
  /** Bên có mã nhỏ hơn là bên đề nghị, tự dò lại đường cho các kết nối còn theo quyền TURN cũ. */
  private refresh() {
    for (const p of this.peers.values())
      if (p.epoch < this.epoch && p.id > this.me && p.pc.signalingState === "stable") void this.restart(p);
  }
  private awaitingRestart() {
    return [...this.peers.values()].some((p) => p.epoch < this.epoch && p.id < this.me);
  }
  private ask() {
    if (performance.now() - this.asked < 3000) return;
    void this.pulse("ask");
  }
  private prune(ids: bigint[]) {
    this.socket?.prune(ids);
    const now = performance.now();
    for (const p of this.peers.values()) {
      if (!ids.includes(p.id) || now - p.seen > this.presence * 3) this.drop(p);
      else if (p.pc.connectionState !== "connected" && now - p.since > connectLimit) {
        p.since = now;
        this.fail(p);
      }
    }
  }
  async toggleMic() {
    const callId = this.call;
    if ((!this.ice && !this.socket) || this.requesting) return;
    if (this.track) {
      this.mute();
      return;
    }
    this.requesting = true;
    this.paint();
    try {
      const stream = await openMicrophone();
      const track = stream.getAudioTracks()[0];
      if (!track || callId !== this.call) {
        for (const t of stream.getTracks()) t.stop();
        return;
      }
      this.track = track;
      track.onended = () => {
        if (this.track === track) this.mute();
      };
      if (this.socket) await this.socket.attach(track);
      else await Promise.all([...this.peers.values()].map((p) => this.attach(p)));
      if (callId === this.call) void this.pulse();
    } catch (e) {
      if (callId !== this.call) return;
      if (this.track) this.mute();
      this.options.issue(microphoneIssue(e));
    } finally {
      if (callId === this.call) {
        this.requesting = false;
        this.paint();
      }
    }
  }
  private mute() {
    this.socket?.mute();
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
    if (kind === Kind.ANSWER) {
      if (!p || p.call !== call || p.exchange !== e.exchangeId || p.pc.signalingState !== "have-local-offer") return;
      p.seen = performance.now();
      p.muted = e.muted;
      try {
        await p.pc.setRemoteDescription({ type: "answer", sdp: tuneOpus(e.sdp, this.bitrate) });
      } catch (error) {
        this.fail(p, error);
      }
      this.paint();
      return;
    }
    if (p && p.call !== call) {
      this.drop(p);
      p = undefined;
    }
    if (p) {
      p.seen = performance.now();
      p.muted = e.muted;
      this.paint();
      if (kind === Kind.OFFER) {
        if (p.exchange === e.exchangeId) return;
        // Bên kia dò lại đường trên cùng kết nối: thương lượng tại chỗ, luồng tiếng không bị đóng.
        if (e.restart && p.pc.signalingState === "stable" && p.pc.remoteDescription) {
          await this.renegotiate(p, e);
          return;
        }
        this.drop(p);
        p = undefined;
      } else {
        // Lời chào JOIN của người đã có kết nối: họ vừa nhận quyền TURN mới hoặc mất đường truyền.
        if (id < this.me || kind !== Kind.JOIN) return;
        if (p.pc.connectionState === "connected" && p.pc.signalingState === "stable") {
          void this.restart(p);
          return;
        }
        if (performance.now() - p.since < 3000) return;
        this.drop(p);
        p = undefined;
      }
    }
    if (!this.ice || !this.room) return;
    if (!hello) await this.connect(id, call, e.muted, e);
    else if (id > this.me) await this.connect(id, call, e.muted);
    else if (kind === Kind.JOIN) this.nudge();
  }
  /** Tạo kết nối mới. Có offer thì trả lời, không có thì mình là bên đề nghị. */
  private async connect(id: bigint, call: string, muted: boolean, offer?: VoiceSignal) {
    const room = this.room;
    if (!this.ice || !room || this.peers.has(id)) return;
    const now = performance.now();
    const next: Peer = {
      id,
      call,
      exchange: offer ? offer.exchangeId : this.nonce(),
      pc: new RTCPeerConnection(this.ice),
      sound: document.createElement("audio"),
      muted,
      blocked: false,
      created: now,
      seen: now,
      epoch: this.epoch,
      repairs: 0,
      since: now,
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
      window.clearTimeout(next.repair);
      const state = pc.connectionState;
      if (state === "connected") {
        next.repairs = 0;
        this.retry = false;
        this.rebuild.delete(id);
      } else if (state === "failed") this.fail(next);
      else if (state === "disconnected") {
        // Mất đường truyền ngắn khi đổi mạng: chờ trình duyệt tự nối lại trước khi dò lại đường.
        next.repair = window.setTimeout(() => {
          if (this.peers.get(id) === next && pc.connectionState === "disconnected") this.fail(next);
        }, 3000);
      }
      this.paint();
    };
    this.paint();
    try {
      if (offer) await pc.setRemoteDescription({ type: "offer", sdp: tuneOpus(offer.sdp, this.bitrate) });
      const channel = offer ? pc.getTransceivers()[0] : pc.addTransceiver("audio", { direction: "sendrecv" });
      if (!channel) throw new Error("Thiếu kênh tiếng");
      channel.direction = "sendrecv";
      next.sender = channel.sender;
      await this.attach(next);
      if (this.peers.get(id) !== next) return;
      const sdp = await localSdp(pc, offer ? "answer" : "offer", { quick: this.quick(), bitrate: this.bitrate });
      if (this.peers.get(id) !== next) return;
      await room.signalVoice({
        kind: offer ? Kind.ANSWER : Kind.OFFER,
        callId: this.call,
        peer: id,
        peerCallId: call,
        exchangeId: next.exchange,
        sdp,
        muted: !this.track,
      });
    } catch (error) {
      this.fail(next, error);
    }
  }
  /** Dò lại đường ICE trên kết nối đang có. Tiếng vẫn đi đường cũ cho tới khi đường mới sẵn sàng. */
  private async restart(p: Peer) {
    const room = this.room;
    if (!room || this.peers.get(p.id) !== p || p.pc.signalingState !== "stable") return;
    p.epoch = this.epoch;
    p.exchange = this.nonce();
    p.since = performance.now();
    try {
      const sdp = await localSdp(p.pc, "offer", { quick: this.quick(), bitrate: this.bitrate, restart: true });
      if (this.peers.get(p.id) !== p) return;
      await room.signalVoice({
        kind: Kind.OFFER,
        restart: true,
        callId: this.call,
        peer: p.id,
        peerCallId: p.call,
        exchangeId: p.exchange,
        sdp,
        muted: !this.track,
      });
    } catch (error) {
      this.fail(p, error);
    }
  }
  private async renegotiate(p: Peer, e: VoiceSignal) {
    const room = this.room;
    if (!room) return;
    p.exchange = e.exchangeId;
    p.since = performance.now();
    try {
      await p.pc.setRemoteDescription({ type: "offer", sdp: tuneOpus(e.sdp, this.bitrate) });
      const sdp = await localSdp(p.pc, "answer", { quick: this.quick(), bitrate: this.bitrate, restart: true });
      if (this.peers.get(p.id) !== p) return;
      p.epoch = this.epoch;
      await room.signalVoice({
        kind: Kind.ANSWER,
        callId: this.call,
        peer: p.id,
        peerCallId: p.call,
        exchangeId: p.exchange,
        sdp,
        muted: !this.track,
      });
    } catch (error) {
      this.fail(p, error);
    }
  }
  /**
   * Bên đề nghị dò lại đường tối đa ba lần rồi dựng lại kết nối. Bên trả lời không tự dựng lại mà xin bên đề nghị
   * xử lý, để hai phía luôn dùng cùng một kết nối.
   */
  private fail(p: Peer, error?: unknown) {
    if (this.peers.get(p.id) !== p) return;
    this.retry = true;
    window.clearTimeout(p.repair);
    if (error instanceof NoRoute && !this.wide && this.access?.urls.some(viaTcp)) {
      // Mạng chặn UDP tới máy chuyển tiếp. Từ giờ xin thêm cổng TCP/TLS cho cuộc gọi này.
      this.wide = true;
      this.ice = this.config();
      this.reconfigure();
    }
    p.repairs++;
    if (p.id < this.me) this.ask();
    else if (p.repairs <= 3 && p.pc.remoteDescription && p.pc.signalingState === "stable") void this.restart(p);
    else {
      this.drop(p);
      this.reconnect(p.id, p.call);
    }
    this.paint();
  }
  private reconnect(id: bigint, call: string) {
    if (!this.ice || !this.members.includes(id)) return;
    const state = this.rebuild.get(id) ?? { attempts: 0 };
    window.clearTimeout(state.timer);
    const delay = Math.min(15_000, 1000 * 2 ** state.attempts++);
    state.timer = window.setTimeout(() => {
      if (this.ice && this.members.includes(id)) void this.connect(id, call, false);
    }, delay);
    this.rebuild.set(id, state);
  }
  private drop(p: Peer) {
    if (this.peers.get(p.id) !== p) return;
    this.peers.delete(p.id);
    window.clearTimeout(p.repair);
    p.pc.close();
    p.sound.pause();
    p.sound.srcObject = null;
    p.sound.remove();
    this.paint();
  }
  private blocked() {
    if (this.socket) return this.socket.blocked;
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
      phase: this.ice || this.socket ? "joined" : this.call ? "joining" : "idle",
      mic: !!this.track,
      requesting: this.requesting,
      quiet: this.quiet,
      speaking: this.socket?.speaking ?? [],
      blocked: this.blocked(),
      retry: this.retry,
      peers:
        this.socket?.peers ??
        [...this.peers.values()].map((p) => ({
          id: p.id,
          muted: p.muted,
          silent: this.silenced.has(p.id),
          connected: p.pc.connectionState === "connected",
        })),
    });
  }
}
