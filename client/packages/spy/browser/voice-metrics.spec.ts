import { fromBinary } from "@bufbuild/protobuf";
import { EnvelopeSchema, SystemOp } from "@bzn/protocol";
import { expect, type Page, test } from "@playwright/test";
import { serve } from "../dev/server.js";

// Bài đo, không chạy trong bộ kiểm thường. Bật bằng BZN_TEST_VOICE_METRICS=1, nên kèm BZN_TEST_VOICE_RELAY=1.
test.skip(process.env.BZN_TEST_VOICE_METRICS !== "1", "Chỉ chạy khi đo thoại");

let trial: Awaited<ReturnType<typeof serve>> | undefined;
let url: string;
test.beforeAll(async () => {
  test.setTimeout(300000);
  const existing = process.env.BZN_SPY_TEST_URL;
  if (existing && /^http:\/\/127\.0\.0\.1:\d+$/.test(existing)) url = existing;
  else {
    trial = await serve();
    url = trial.origin;
  }
});
test.afterAll(async () => {
  await trial?.close();
});

const click = (p: Page, name: string) => p.getByRole("button", { name, exact: true }).click();
type Probe = Window & { links: RTCPeerConnection[]; offers: number; level?: (gain: number) => void };

async function prepare(p: Page, signals: number[], index: number) {
  await p.addInitScript(() => {
    const probe = window as unknown as Probe;
    probe.links = [];
    probe.offers = 0;
    window.RTCPeerConnection = class extends RTCPeerConnection {
      constructor(config?: RTCConfiguration) {
        super(config);
        probe.links.push(this);
        this.addEventListener("signalingstatechange", () => {
          if (this.signalingState !== "stable") probe.offers++;
        });
      }
    };
    // Nguồn tiếng điều khiển được để đo riêng lúc nói và lúc im lặng. Mic giả lập của Chromium phát liên tục.
    const open = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
    navigator.mediaDevices.getUserMedia = async (constraints) => {
      if (!constraints?.audio) return open(constraints);
      const ctx = new AudioContext();
      await ctx.resume();
      const voice = ctx.createOscillator();
      voice.frequency.value = 220;
      const wobble = ctx.createOscillator();
      wobble.frequency.value = 3;
      const depth = ctx.createGain();
      depth.gain.value = 120;
      wobble.connect(depth).connect(voice.frequency);
      const gain = ctx.createGain();
      gain.gain.value = 0.3;
      const out = ctx.createMediaStreamDestination();
      voice.connect(gain).connect(out);
      voice.start();
      wobble.start();
      probe.level = (value) => {
        gain.gain.value = value;
      };
      return out.stream;
    };
  });
  p.on("websocket", (ws) =>
    ws.on("framesent", ({ payload }) => {
      if (typeof payload === "string") return;
      try {
        if (fromBinary(EnvelopeSchema, payload).op === SystemOp.ROOM_VOICE) signals[index] = (signals[index] ?? 0) + 1;
      } catch {
        // Khung không phải envelope thì bỏ qua.
      }
    }),
  );
}

const sample = (p: Page) =>
  p.evaluate(async () => {
    const links = (window as unknown as Probe).links;
    const live = links.filter((pc) => pc.connectionState === "connected");
    let sent = 0,
      packetsSent = 0,
      received = 0,
      relay = 0;
    const protocols: string[] = [];
    let route = "";
    for (const pc of live) {
      const stats = await pc.getStats();
      stats.forEach((s) => {
        if (s.type === "outbound-rtp" && s.kind === "audio") {
          sent += (s.bytesSent ?? 0) + (s.headerBytesSent ?? 0);
          packetsSent += s.packetsSent ?? 0;
        }
        if (s.type === "inbound-rtp" && s.kind === "audio") received += s.packetsReceived ?? 0;
        if (s.type === "local-candidate" && s.candidateType === "relay") {
          relay++;
          protocols.push(String(s.relayProtocol ?? s.protocol));
        }
        if (s.type === "transport" && s.selectedCandidatePairId) {
          const pair = stats.get(s.selectedCandidatePairId);
          const local = stats.get(pair.localCandidateId);
          route = `${local?.candidateType}/${local?.relayProtocol ?? local?.protocol}`;
        }
      });
    }
    const offers = (window as unknown as Probe).offers;
    return { at: performance.now(), sent, packetsSent, received, relay, protocols, route, pcs: links.length, offers };
  });

test("đo thoại hai người: thời gian vào, cổng TURN, băng thông, số tín hiệu", async ({
  browser,
  browserName,
  page,
}) => {
  test.skip(browserName !== "chromium", "Dùng thiết bị âm thanh mô phỏng của Chromium");
  test.setTimeout(180_000);
  const window = Number(process.env.BZN_VOICE_METRICS_SECONDS ?? 50);
  const other = await browser.newPage();
  const pages = [page, other];
  const signals = [0, 0];
  try {
    await Promise.all(pages.map((p, i) => prepare(p, signals, i)));
    await page.goto(url);
    await page.locator("#nickname").fill("Linh");
    await click(page, "Tạo phòng");
    await page.locator("#confirm-create").click();
    const code = ((await page.locator(".number").textContent()) ?? "").split(" ").at(-1);
    await other.goto(`${url}#room=${code}`);
    await other.locator("#nickname").fill("Sơn");
    await click(other, "Tham gia");
    const start = Date.now();
    await Promise.all(pages.map((p) => click(p, "Chỉ nghe")));
    await Promise.all(pages.map((p) => expect(p.locator("#voice")).toHaveAttribute("data-connected", "1")));
    const connectMs = Date.now() - start;
    await Promise.all(pages.map((p) => click(p, "Bật mic")));
    await expect.poll(async () => (await sample(other)).received, { timeout: 20_000 }).toBeGreaterThan(50);
    signals.fill(0);
    const first = await sample(page);
    const firstOther = await sample(other);
    const rate = (a: Awaited<ReturnType<typeof sample>>, b: Awaited<ReturnType<typeof sample>>) => {
      const s = (b.at - a.at) / 1000;
      return {
        kbps: Math.round(((b.sent - a.sent) * 8) / s / 100) / 10,
        pps: Math.round((b.packetsSent - a.packetsSent) / s),
      };
    };
    await page.waitForTimeout(15_000);
    const talked = await sample(page);
    await page.evaluate(() => (window as unknown as Probe).level?.(0));
    await page.waitForTimeout(2_000);
    const hushed = await sample(page);
    await page.waitForTimeout(15_000);
    const quiet = await sample(page);
    await page.waitForTimeout(Math.max(0, window * 1000 - 32_000));
    const last = await sample(page);
    const lastOther = await sample(other);
    const seconds = (last.at - first.at) / 1000;
    const result = {
      connectMs,
      relayCandidatesPerLink: first.relay,
      relayProtocols: first.protocols,
      route: last.route,
      talking: rate(first, talked),
      silent: rate(hushed, quiet),
      packetsReceivedDelta: lastOther.received - firstOther.received,
      signalsPerMinute: signals.map((n) => Math.round((n * 600) / seconds) / 10),
      links: { before: [first.pcs, firstOther.pcs], after: [last.pcs, lastOther.pcs] },
      negotiationsDuringWindow: [last.offers - first.offers, lastOther.offers - firstOther.offers],
      windowSeconds: Math.round(seconds),
    };
    console.log(`VOICE_METRICS ${JSON.stringify(result)}`);
    await Promise.all(pages.map((p) => expect(p.locator("#voice")).toHaveAttribute("data-connected", "1")));
    expect(result.packetsReceivedDelta).toBeGreaterThan(0);
  } finally {
    await other.close();
    if (await page.locator(".number").isVisible()) await click(page, "Rời phòng");
  }
});
