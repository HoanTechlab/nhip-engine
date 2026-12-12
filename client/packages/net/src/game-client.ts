import { create, fromBinary, toBinary } from "@bufbuild/protobuf";
import {
  type BauCuaFace,
  type Currency,
  InstantOp,
  type RoomSnapshotResponse,
  RoomSnapshotResponseSchema,
  RoundBetRequestSchema,
  RoundBetResponseSchema,
  RoundOp,
  type RoundState,
  RoundStateSchema,
  SpinRequestSchema,
  SpinResponseSchema,
} from "@bzn/protocol";
import type { Connection } from "./connection.js";

/** Dùng chung Connection với sảnh, số dư và các game khác. */
export class BauCuaRoom {
  constructor(
    private readonly connection: Connection,
    readonly roomId: bigint,
  ) {}

  async join() {
    return fromBinary(RoundStateSchema, (await this.connection.joinRoom(this.roomId)).state);
  }

  async state() {
    return fromBinary(RoundStateSchema, (await this.connection.getRoomSnapshot(this.roomId)).state);
  }

  /** Nhận ảnh chụp khi vào lại phòng và tin trạng thái đã commit, theo thứ tự journal. */
  watch(listener: (state: RoundState) => void) {
    let version = BigInt(-1);
    const load = (snapshot: RoomSnapshotResponse) => {
      if (BigInt(snapshot.roomId) !== this.roomId || BigInt(snapshot.version) <= version) return;
      const state = fromBinary(RoundStateSchema, snapshot.state);
      version = BigInt(snapshot.version);
      listener(state);
    };
    const stopEvent = this.connection.subscribe(RoundOp.STATE, (env) =>
      load(fromBinary(RoomSnapshotResponseSchema, env.body)),
    );
    const stopJoin = this.connection.on("roomSnapshot", ({ snapshot }) => load(snapshot));
    const stopResync = this.connection.on("resynced", ({ snapshots }) => snapshots.forEach(load));
    return () => {
      stopEvent();
      stopJoin();
      stopResync();
    };
  }

  remainingMs(closesAt: bigint) {
    return Math.max(0, Number(closesAt) - this.connection.serverNow());
  }

  async bet(actionId: string, round: bigint, selection: BauCuaFace, amount: bigint, currency: Currency) {
    const request = create(RoundBetRequestSchema, { actionId, round, selection, amount, currency });
    const response = await this.connection.sendAction(
      RoundOp.BET,
      this.roomId,
      toBinary(RoundBetRequestSchema, request),
      actionId,
    );
    return fromBinary(RoundBetResponseSchema, response.body);
  }
}

/** Một lượt có thể gửi lại bằng cùng actionId qua bất kỳ gateway nào. */
export class MiniPokerRoom {
  constructor(
    private readonly connection: Connection,
    readonly roomId: bigint,
  ) {}

  async join() {
    await this.connection.joinRoom(this.roomId);
  }

  async spin(actionId: string, amount: bigint, currency: Currency) {
    const request = create(SpinRequestSchema, { actionId, currency, amount });
    const response = await this.connection.sendAction(
      InstantOp.SPIN,
      this.roomId,
      toBinary(SpinRequestSchema, request),
      actionId,
    );
    return fromBinary(SpinResponseSchema, response.body);
  }
}
