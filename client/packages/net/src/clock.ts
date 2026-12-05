/**
 * Ước lượng độ lệch đồng hồ so với server từ vòng HELLO. Mẫu có RTT thấp nhất thì sai số nhỏ nhất (tối đa RTT/2),
 * nên giữ mẫu đó; mẫu cũ hơn `maxAgeMs` bị thay dù RTT cao hơn (đồng hồ máy có thể trôi hoặc bị chỉnh).
 */
export class ServerClock {
  private best: { offsetMs: number; rttMs: number; takenAt: number } | undefined;

  constructor(
    private readonly now: () => number,
    private readonly maxAgeMs = 10 * 60_000,
  ) {}

  /** `sentAt`/`receivedAt`: giờ máy lúc gửi HELLO và lúc nhận trả lời; `serverMs`: `HelloResponse.server_time_ms`. */
  sample(sentAt: number, receivedAt: number, serverMs: number): void {
    const rttMs = Math.max(0, receivedAt - sentAt);
    // Server đọc đồng hồ khoảng giữa hành trình.
    const offsetMs = serverMs - (sentAt + rttMs / 2);
    const best = this.best;
    if (!best || rttMs <= best.rttMs || receivedAt - best.takenAt > this.maxAgeMs) {
      this.best = { offsetMs, rttMs, takenAt: receivedAt };
    }
  }

  get offsetMs(): number {
    return this.best?.offsetMs ?? 0;
  }

  /** RTT của mẫu đang dùng (sai số tối đa là một nửa); undefined nếu chưa có mẫu. */
  get rttMs(): number | undefined {
    return this.best?.rttMs;
  }

  serverNow(): number {
    return this.now() + this.offsetMs;
  }
}
