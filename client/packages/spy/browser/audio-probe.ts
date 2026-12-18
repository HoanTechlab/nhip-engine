import type { Page } from "@playwright/test";
export type Probe = Window & {
  speakers: Map<GainNode, number>;
  sound: WeakMap<AudioBufferSourceNode, GainNode>;
  links: RTCPeerConnection[];
  tracks: MediaStreamTrack[];
};
export const observeAudio = (p: Page) => installProbe(p, false);
export const observeTone = (p: Page) => installProbe(p, true);
async function installProbe(p: Page, tone: boolean) {
  await p.addInitScript((useTone) => {
    const probe = window as unknown as Probe;
    probe.speakers = new Map();
    probe.sound = new WeakMap();
    const connect = AudioBufferSourceNode.prototype.connect;
    AudioBufferSourceNode.prototype.connect = function (this: AudioBufferSourceNode, target: AudioNode) {
      if (target instanceof GainNode) probe.sound.set(this, target);
      return Reflect.apply(connect, this, [target]);
    } as typeof connect;
    const start = AudioBufferSourceNode.prototype.start;
    AudioBufferSourceNode.prototype.start = function (...args) {
      const gain = probe.sound.get(this);
      if (
        gain?.gain.value &&
        this.context.state === "running" &&
        this.buffer?.getChannelData(0).some((x) => Math.abs(x) > 0.002)
      ) {
        probe.speakers.set(gain, (probe.speakers.get(gain) ?? 0) + 1);
      }
      return start.apply(this, args);
    };
    probe.links = [];
    probe.tracks = [];
    if (typeof RTCPeerConnection !== "undefined")
      window.RTCPeerConnection = class extends RTCPeerConnection {
        constructor(config?: RTCConfiguration) {
          super(config);
          probe.links.push(this);
        }
      };
    // Firefox và WebKit chạy thử với âm chuẩn để không chạm mic thật.
    // Giữ cùng một đối tượng từ lúc nạp trang. WebKit có thể tạo lại đối tượng MediaDevices.
    if (useTone)
      Object.defineProperty(navigator, "mediaDevices", { value: navigator.mediaDevices, configurable: true });
    const open = useTone
      ? async () => {
          const audio = new AudioContext();
          const output = audio.createMediaStreamDestination();
          const source = audio.createOscillator();
          source.connect(output);
          source.start();
          await audio.resume();
          const track = output.stream.getAudioTracks()[0];
          if (!track) throw new Error("Thiếu nguồn âm chuẩn");
          const stop = track.stop.bind(track);
          track.stop = () => {
            stop();
            void audio.close();
          };
          return output.stream;
        }
      : navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
    navigator.mediaDevices.getUserMedia = async (constraints) => {
      const stream = await open(constraints);
      probe.tracks.push(...stream.getTracks());
      return stream;
    };
  }, tone);
}
export const audioState = (p: Page) =>
  p.evaluate(async () => {
    const { links, tracks, speakers } = window as unknown as Probe;
    const pc = links.at(-1);
    let energy = 0,
      packets = 0,
      route = "";
    if (pc && pc.connectionState === "connected") {
      const stats = await pc.getStats();
      stats.forEach((s) => {
        if (s.type === "inbound-rtp" && s.kind === "audio") {
          energy = s.totalAudioEnergy;
          packets = s.packetsReceived;
        }
        if (s.type === "transport" && s.selectedCandidatePairId)
          route = stats.get(stats.get(s.selectedCandidatePairId).localCandidateId)?.candidateType;
      });
    }
    if (speakers.size) {
      packets = [...speakers.values()].reduce((sum, n) => sum + n, 0);
      route = "socket";
    }
    return {
      audible: speakers.size,
      energy,
      packets,
      route,
      live: tracks.filter((t) => t.readyState === "live").length,
      open: links.filter((c) => c.connectionState !== "closed").length,
    };
  });
