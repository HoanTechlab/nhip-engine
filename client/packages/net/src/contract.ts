import { create, toBinary } from "@bufbuild/protobuf";
import { BinaryReader, WireType } from "@bufbuild/protobuf/wire";
import { EnvelopeSchema, InstantOp, RoundOp, StateOp } from "@bzn/protocol";
import { BznNetError } from "./errors.js";

export const FRAME_LIMIT = 64 * 1024;

/** Đo cả khung, kể cả mã yêu cầu và mã phòng. */
export function encodeFrame(op: number, body: Uint8Array, room: bigint, rid: number, limit: number): Uint8Array {
  if (body.length <= limit) {
    const bytes = toBinary(EnvelopeSchema, create(EnvelopeSchema, { op, rid: BigInt(rid), room, body }));
    if (bytes.length <= limit) return bytes;
  }
  throw new BznNetError(`Khung vượt ${limit} byte`, { retryable: false });
}

/** Bốn trường có tối đa 4 byte thẻ và 5 + 8 + 10 + 5 byte giá trị hoặc độ dài.
 * Chỉ mã hoá thử các lệnh gần trần, chừa rid lớn nhất biểu diễn chính xác trong JS.
 */
export function checkActionSize(op: number, body: Uint8Array, room: bigint, limit: number) {
  if (body.length + 32 > limit) encodeFrame(op, body, room, Number.MAX_SAFE_INTEGER, limit);
}

/** Kiểm cả số lần xuất hiện. Bộ giải mã protobuf thường chỉ giữ trường đơn cuối cùng. */
export function validateAction(op: number, body: Uint8Array, actionId: string) {
  if (op !== RoundOp.BET && op !== InstantOp.SPIN && op !== InstantOp.SPIN_WITH_PARAMETERS && op !== StateOp.COMMAND)
    return;
  const reader = new BinaryReader(body);
  let valid = false;
  let hasParameters = false;
  while (reader.pos < reader.len) {
    const [field, type] = reader.tag();
    if (field === 4 && (op === InstantOp.SPIN || op === InstantOp.SPIN_WITH_PARAMETERS)) {
      if (hasParameters || type !== WireType.LengthDelimited || op !== InstantOp.SPIN_WITH_PARAMETERS) {
        throw new BznNetError("Tham số lượt không khớp mã lệnh", { retryable: false });
      }
      const length = reader.bytes().length;
      if (length < 1 || length > 1024) throw new BznNetError("Độ dài tham số lượt không hợp lệ", { retryable: false });
      hasParameters = true;
      continue;
    }
    if (field !== 1) {
      reader.skip(type, field);
      continue;
    }
    if (valid || type !== WireType.LengthDelimited || reader.string() !== actionId) {
      throw new BznNetError("actionId lặp hoặc không khớp với lệnh", { retryable: false });
    }
    valid = true;
  }
  if (op === InstantOp.SPIN_WITH_PARAMETERS && !hasParameters)
    throw new BznNetError("Thiếu tham số lượt", { retryable: false });
  if (!valid || !/^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(actionId)) {
    throw new BznNetError("Cần actionId UUIDv7", { retryable: false });
  }
}
