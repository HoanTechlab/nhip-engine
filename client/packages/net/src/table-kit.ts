import { SystemOp, TableAction, TableRequestSchema, type TableView, TableViewSchema } from "@bzn/protocol";
import type { Connection } from "./connection.js";
import { SeatClient } from "./lobby.js";

/** Mã của từng thao tác do ứng dụng giữ lại khi mất phản hồi. Lệnh gắn đúng lần nhận ghế. */
export class TableKit {
  readonly seats: SeatClient;
  constructor(
    private readonly connection: Connection,
    readonly roomId: bigint,
  ) {
    this.seats = new SeatClient(connection, roomId);
  }

  async join() {
    await this.connection.joinRoom(this.roomId);
    return this.view();
  }

  view() {
    return this.connection.requestMessage(
      SystemOp.TABLE,
      TableRequestSchema,
      { action: TableAction.VIEW },
      TableViewSchema,
      { room: this.roomId },
    );
  }

  buyIn(actionId: string, reservationId: string, terms: Pick<TableView, "currency" | "buyIn" | "stake" | "fee">) {
    const { currency, buyIn, stake, fee } = terms;
    return this.connection.requestMessage(
      SystemOp.TABLE,
      TableRequestSchema,
      { action: TableAction.BUY_IN, actionId, reservationId, currency, buyIn, stake, fee },
      TableViewSchema,
      { room: this.roomId },
    );
  }

  pick(actionId: string, shown: Pick<TableView, "reservationId" | "hand">, choice: number) {
    if (!Number.isInteger(choice) || choice < 1 || choice > 3) throw new RangeError("Lựa chọn từ 1 đến 3");
    return this.connection.requestMessage(
      SystemOp.TABLE,
      TableRequestSchema,
      { action: TableAction.PICK, actionId, reservationId: shown.reservationId, hand: shown.hand, choice },
      TableViewSchema,
      { room: this.roomId },
    );
  }

  /** Đề nghị rời. Chờ kết thúc ván và hoàn tiền trước khi coi là đã trả xong. */
  requestExit(actionId: string, reservationId: string) {
    return this.connection.requestMessage(
      SystemOp.TABLE,
      TableRequestSchema,
      { action: TableAction.LEAVE, actionId, reservationId },
      TableViewSchema,
      { room: this.roomId },
    );
  }

  /** Chỉ ngừng xem trên kết nối này. */
  leave() {
    return this.connection.leaveRoom(this.roomId);
  }
}
