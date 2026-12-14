import { Currency, type RoundView } from "@bzn/protocol";
import type { Connection } from "./connection.js";
import { InstantRoom, RoundRoom } from "./game-client.js";

/** Một mã UUIDv7 cho một thao tác. Giá trị thời gian lấy từ đồng hồ máy chủ. */
export function createActionId(serverTimeMs: number): string {
  let ms = Math.floor(serverTimeMs);
  if (!Number.isSafeInteger(ms) || ms <= 0 || ms >= 2 ** 48) throw new RangeError("Giờ máy chủ không hợp lệ");
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  for (let k = 5; k >= 0; k--) {
    bytes[k] = ms % 256;
    ms = Math.floor(ms / 256);
  }
  bytes[6] = ((bytes[6] ?? 0) & 15) | 112;
  bytes[8] = ((bytes[8] ?? 0) & 63) | 128;
  return [...bytes].map((b, i) => ([4, 6, 8, 10].includes(i) ? "-" : "") + b.toString(16).padStart(2, "0")).join("");
}

export interface Stake {
  readonly amount: bigint;
  readonly currency: Currency;
}

/** Chặn bấm lặp khi chưa có biên nhận. Connection giữ và gửi lại nguyên lệnh trong lúc đổi cổng. */
class PendingPlay {
  private active: string | undefined;
  constructor(
    private readonly connection: Connection,
    private readonly room: bigint,
  ) {}

  get actionId(): string | undefined {
    return this.active ?? this.connection.pendingActions().find((action) => action.room === this.room)?.actionId;
  }

  async run<T>(now: number, stake: Stake, execute: (key: string) => Promise<T>): Promise<T> {
    if (!this.connection.joinedRooms.includes(this.room) || this.connection.state !== "ready")
      throw new Error("Phòng chưa sẵn sàng");
    if (this.actionId) throw new Error("Đang chờ biên nhận của lượt trước");
    if (typeof stake.amount !== "bigint" || stake.amount <= BigInt(0) || stake.amount > BigInt("9223372036854775807")) {
      throw new RangeError("Mức cược không hợp lệ");
    }
    if (stake.currency !== Currency.VIN && stake.currency !== Currency.XU)
      throw new RangeError("Loại tiền không hợp lệ");
    this.active = createActionId(now);
    try {
      return await execute(this.active);
    } finally {
      this.active = undefined;
    }
  }
}

export class InstantKit extends InstantRoom {
  private readonly play = new PendingPlay(this.connection, this.roomId);

  get pendingActionId(): string | undefined {
    return this.play.actionId;
  }

  submit({ amount, currency, parameters }: Stake & { readonly parameters?: Uint8Array }) {
    return this.play.run(this.connection.serverNow(), { amount, currency }, (key) =>
      this.spin(key, amount, currency, parameters),
    );
  }
}

export class RoundKit extends RoundRoom {
  private readonly play = new PendingPlay(this.connection, this.roomId);

  get pendingActionId(): string | undefined {
    return this.play.actionId;
  }

  /** Gửi đúng ván người chơi đang nhìn thấy. Máy chủ quyết định vé còn trong hạn. */
  async submit(
    displayed: Pick<RoundView, "round" | "betsOpen" | "betClosesAtMs">,
    { amount, currency, selection }: Stake & { readonly selection: number },
  ) {
    const round = BigInt(displayed.round);
    const until = BigInt(displayed.betClosesAtMs);
    const now = this.connection.serverNow();
    if (
      !displayed.betsOpen ||
      round <= BigInt(0) ||
      round > BigInt("18446744073709551615") ||
      until < BigInt(0) ||
      (until > BigInt(0) && Number(until) <= now)
    ) {
      throw new Error("Ván đã đóng");
    }
    if (!Number.isInteger(selection) || selection < -2147483648 || selection > 2147483647) {
      throw new RangeError("Lựa chọn không hợp lệ");
    }
    return this.play.run(now, { amount, currency }, (key) => this.bet(key, round, selection, amount, currency));
  }
}
