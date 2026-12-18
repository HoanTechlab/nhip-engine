import { GatewayError, type HostedRoom } from "@bzn/net";
import { ErrorCode, VoiceKind as Kind, type VoiceSignal } from "@bzn/protocol";
import captureUrl from "./capture.js?url&no-inline";
import { decode, encode } from "./codec.js";

type Listener = { call: string; muted: boolean; gain: GainNode; next: number };

/** Nhánh WSS dành cho một nút phòng. Không lặp lại gói âm thanh khi nối lại hoặc khi đường truyền chậm. */
export class SocketAudio {
  private listeners = new Map<bigint, Listener>();
  private source?: MediaStreamAudioSourceNode | undefined;
  private capture?: AudioWorkletNode | undefined;
  private module?: Promise<void>;
  private quiet = false;
  private pending = 0;
  private active = false;
  private activity = new Map<bigint, number>();

  constructor(
    private context: AudioContext,
    private room: HostedRoom,
    private callId: string,
    private me: bigint,
    private silenced: Set<bigint>,
    private denied: () => void,
    private changed: () => void,
  ) {
    context.onstatechange = () => this.changed();
  }
  get peers() {
    return [...this.listeners].map(([id, p]) => ({
      id,
      muted: p.muted,
      silent: this.silenced.has(id),
      connected: true,
    }));
  }
  get speaking() {
    return [...this.activity.keys()];
  }
  // Chỉ đổi giao diện ở đầu và cuối tiếng nói, không vẽ lại theo từng khung.
  private detect(id: bigint, samples: Float32Array) {
    if (!samples.some((value) => Math.abs(value) > 0.015)) return;
    const timer = this.activity.get(id);
    window.clearTimeout(timer);
    this.activity.set(
      id,
      window.setTimeout(() => {
        this.activity.delete(id);
        this.changed();
      }, 420),
    );
    if (timer === undefined) this.changed();
  }
  private stopSpeaking(id: bigint) {
    window.clearTimeout(this.activity.get(id));
    this.activity.delete(id);
  }
  get blocked() {
    return this.context.state !== "running";
  }
  sound(quiet: boolean) {
    this.quiet = quiet;
    for (const [id, p] of this.listeners) p.gain.gain.value = quiet || this.silenced.has(id) ? 0 : 1;
    if (!quiet && this.blocked) void this.context.resume().catch(() => this.changed());
  }
  private remove(id: bigint) {
    this.stopSpeaking(id);
    this.listeners.get(id)?.gain.disconnect();
    this.listeners.delete(id);
  }
  prune(ids: bigint[]) {
    for (const id of this.listeners.keys()) if (!ids.includes(id)) this.remove(id);
  }
  sync(participants: VoiceSignal[]) {
    this.prune(participants.map((p) => p.peer));
    for (const p of participants) this.receive(p);
  }
  receive(event: VoiceSignal) {
    const { peer: id, callId, kind, muted } = event;
    const p = this.listeners.get(id);
    if (kind === Kind.AUDIO) {
      if (!p || p.call !== callId || p.muted || !p.gain.gain.value || this.blocked) return;
      const now = this.context.currentTime;
      if (p.next > now + 0.28) return;
      const samples = decode(event.audio);
      if (!samples) return;
      this.detect(id, samples);
      const source = this.context.createBufferSource();
      source.buffer = this.context.createBuffer(1, samples.length, 16000);
      source.buffer.copyToChannel(samples, 0);
      source.connect(p.gain);
      const start = p.next < now ? now + 0.09 : p.next;
      source.start(start);
      p.next = start + source.buffer.duration;
      return;
    }
    if (kind === Kind.LEAVE) {
      if (p?.call === callId) this.remove(id);
    } else if (kind === Kind.JOIN || kind === Kind.PRESENCE) {
      if (p?.call !== callId) {
        this.remove(id);
        const gain = this.context.createGain();
        gain.gain.value = this.quiet || this.silenced.has(id) ? 0 : 1;
        gain.connect(this.context.destination);
        this.listeners.set(id, { call: callId, muted, gain, next: 0 });
      } else p.muted = muted;
    }
  }
  async attach(track: MediaStreamTrack) {
    this.mute();
    this.module ??= this.context.audioWorklet.addModule(captureUrl);
    await this.module;
    if (track.readyState !== "live" || this.context.state === "closed") return;
    this.capture = new AudioWorkletNode(this.context, "bzn-capture", {
      numberOfOutputs: 0,
      channelCount: 1,
      channelCountMode: "explicit",
    });
    this.source = this.context.createMediaStreamSource(new MediaStream([track]));
    this.capture.port.onmessage = ({ data }: MessageEvent<Float32Array>) => {
      if (!this.active || track.readyState !== "live") return;
      this.detect(this.me, data);
      if (this.pending >= 4 || !this.listeners.size) return;
      this.pending++;
      void this.room
        .signalVoice({ kind: Kind.AUDIO, callId: this.callId, audio: encode(data) })
        .catch((err: unknown) => {
          if (this.active && err instanceof GatewayError && err.code === ErrorCode.PERMISSION_DENIED) this.denied();
        })
        .finally(() => this.pending--);
    };
    this.source.connect(this.capture);
  }
  enable() {
    if (this.capture) this.active = true;
  }
  mute() {
    this.stopSpeaking(this.me);
    this.active = false;
    this.source?.disconnect();
    this.capture?.port.close();
    this.capture?.disconnect();
    this.capture = this.source = undefined;
  }
  close() {
    this.mute();
    this.prune([]);
    this.context.onstatechange = null;
    void this.context.close();
  }
}
