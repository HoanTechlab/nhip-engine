import { create, fromBinary, toBinary } from "@bufbuild/protobuf";
import {
  type Currency,
  InstantOp,
  type InstantReceipt,
  InstantReceiptSchema,
  type RoomSnapshotResponse,
  RoomSnapshotResponseSchema,
  RoundActionSchema,
  RoundBetResponseSchema,
  RoundOp,
  type RoundView,
  RoundViewSchema,
  SpinRequestSchema,
  StateCommandSchema,
  StateOp,
  StateReceiptSchema,
} from "@bzn/protocol";
import type { Connection } from "./connection.js";

abstract class WatchedRoom<T> {
  constructor(
    protected readonly connection: Connection,
    readonly roomId: bigint,
  ) {}

  protected abstract readonly eventOp: number;
  protected abstract decode(snapshot: RoomSnapshotResponse): T;

  async join() {
    return this.decode(await this.connection.joinRoom(this.roomId));
  }

  async state() {
    return this.decode(await this.connection.getRoomSnapshot(this.roomId));
  }

  /** Gộp sự kiện với ảnh chụp khi vào phòng và khi đồng bộ lại theo phiên bản đã ghi. */
  watch(listener: (state: T) => void) {
    let version = BigInt(-1);
    const load = (snapshot: RoomSnapshotResponse) => {
      if (BigInt(snapshot.roomId) !== this.roomId || BigInt(snapshot.version) <= version) return;
      const state = this.decode(snapshot);
      version = BigInt(snapshot.version);
      listener(state);
    };
    const stopEvent = this.connection.subscribeMessage(this.eventOp, RoomSnapshotResponseSchema, load);
    const stopJoin = this.connection.on("roomSnapshot", ({ snapshot }) => load(snapshot));
    const stopResync = this.connection.on("resynced", ({ snapshots }) => snapshots.forEach(load));
    return () => {
      stopEvent();
      stopJoin();
      stopResync();
    };
  }

  leave() {
    return this.connection.leaveRoom(this.roomId);
  }
}

/** Lệnh do module định nghĩa. Gửi lại đúng actionId, phiên bản và nội dung khi chưa có kết quả. */
export class StateRoom extends WatchedRoom<RoomSnapshotResponse> {
  protected readonly eventOp = StateOp.CHANGED;

  protected decode(snapshot: RoomSnapshotResponse) {
    return snapshot;
  }

  async command(actionId: string, expectedVersion: bigint, command: number, payload: Uint8Array) {
    const request = create(StateCommandSchema, { actionId, expectedVersion, command, payload });
    const response = await this.connection.sendAction(
      StateOp.COMMAND,
      this.roomId,
      toBinary(StateCommandSchema, request),
      actionId,
    );
    return fromBinary(StateReceiptSchema, response.body);
  }
}

export abstract class RoundClient<T> extends WatchedRoom<T> {
  protected readonly eventOp = RoundOp.STATE;

  remainingMs(closesAt: bigint) {
    return Math.max(0, Number(closesAt) - this.connection.serverNow());
  }

  async bet(actionId: string, round: bigint, selection: number, amount: bigint, currency: Currency) {
    const request = create(RoundActionSchema, { actionId, round, selection, amount, currency });
    const response = await this.connection.sendAction(
      RoundOp.BET,
      this.roomId,
      toBinary(RoundActionSchema, request),
      actionId,
    );
    return fromBinary(RoundBetResponseSchema, response.body);
  }
}

export class RoundRoom extends RoundClient<RoundView> {
  protected decode(snapshot: RoomSnapshotResponse) {
    return fromBinary(RoundViewSchema, snapshot.state);
  }
}

export abstract class InstantClient<T> {
  constructor(
    protected readonly connection: Connection,
    readonly roomId: bigint,
  ) {}

  protected abstract decode(body: Uint8Array): T;

  async join() {
    await this.connection.joinRoom(this.roomId);
  }

  leave() {
    return this.connection.leaveRoom(this.roomId);
  }

  async spin(actionId: string, amount: bigint, currency: Currency, parameters: Uint8Array = new Uint8Array(0)) {
    if (parameters.byteLength > 1024) throw new RangeError("Tham số lượt vượt 1024 byte");
    const request = create(SpinRequestSchema, { actionId, currency, amount, parameters });
    const response = await this.connection.sendAction(
      parameters.byteLength ? InstantOp.SPIN_WITH_PARAMETERS : InstantOp.SPIN,
      this.roomId,
      toBinary(SpinRequestSchema, request),
      actionId,
    );
    return this.decode(response.body);
  }
}

export class InstantRoom extends InstantClient<InstantReceipt> {
  protected decode(body: Uint8Array) {
    return fromBinary(InstantReceiptSchema, body);
  }
}
