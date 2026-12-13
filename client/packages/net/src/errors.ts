import { ErrorCode } from "@bzn/protocol";

/** Gốc của mọi lỗi do `@bzn/net` ném ra. */
export class BznNetError extends Error {
  /** Gửi lại ĐÚNG yêu cầu này là an toàn (lệnh chắc chắn chưa chạy, hoặc chỉ đọc). */
  readonly retryable: boolean;
  /** Lệnh có thể đã chạy; tra theo actionId, không tạo lệnh mới. */
  readonly outcomeUnknown: boolean;

  constructor(message: string, opts: { retryable: boolean; outcomeUnknown?: boolean }) {
    super(message);
    this.name = new.target.name;
    this.retryable = opts.retryable;
    this.outcomeUnknown = opts.outcomeUnknown ?? false;
  }
}

/** Server trả lỗi trong `Envelope.error`. */
export class GatewayError extends BznNetError {
  readonly code: ErrorCode;
  readonly op: number;
  /** Gợi ý chờ trước khi gửi lại (0 nếu không có). */
  readonly retryAfterMs: number;

  constructor(code: ErrorCode, message: string, op: number, retryAfterMs: number, opts: { retryable: boolean }) {
    super(`${ErrorCode[code] ?? code}: ${message}`, {
      retryable: opts.retryable,
      outcomeUnknown: code === ErrorCode.OUTCOME_UNKNOWN,
    });
    this.code = code;
    this.op = op;
    this.retryAfterMs = retryAfterMs;
  }
}

export class RateLimitedError extends GatewayError {}
export class UnavailableError extends GatewayError {}
export class OutcomeUnknownError extends GatewayError {}
export class ServerDrainingError extends GatewayError {}
export class UnauthenticatedError extends GatewayError {}
export class VersionUnsupportedError extends GatewayError {}
export class ResumeFailedError extends GatewayError {}
export class InsufficientFundsError extends GatewayError {}
export class PermissionDeniedError extends GatewayError {}
export class NotFoundError extends GatewayError {}

/** Ánh xạ mã lỗi chuẩn (`ErrorCode`) sang lớp lỗi có kiểu. */
export function gatewayErrorFrom(
  error: { code: ErrorCode; message: string; retryAfterMs: number },
  op: number,
): GatewayError {
  const { code, message, retryAfterMs } = error;
  switch (code) {
    case ErrorCode.RATE_LIMITED:
      return new RateLimitedError(code, message, op, retryAfterMs, { retryable: true });
    case ErrorCode.UNAVAILABLE:
      return new UnavailableError(code, message, op, retryAfterMs, { retryable: true });
    case ErrorCode.OUTCOME_UNKNOWN:
      return new OutcomeUnknownError(code, message, op, retryAfterMs, { retryable: false });
    case ErrorCode.SERVER_DRAINING:
      return new ServerDrainingError(code, message, op, retryAfterMs, { retryable: true });
    case ErrorCode.UNAUTHENTICATED:
      return new UnauthenticatedError(code, message, op, retryAfterMs, { retryable: false });
    case ErrorCode.VERSION_UNSUPPORTED:
      return new VersionUnsupportedError(code, message, op, retryAfterMs, { retryable: false });
    case ErrorCode.RESUME_FAILED:
      return new ResumeFailedError(code, message, op, retryAfterMs, { retryable: false });
    case ErrorCode.ROOM_MOVED:
      return new GatewayError(code, message, op, retryAfterMs, { retryable: true });
    case ErrorCode.INSUFFICIENT_FUNDS:
      return new InsufficientFundsError(code, message, op, retryAfterMs, { retryable: false });
    case ErrorCode.PERMISSION_DENIED:
      return new PermissionDeniedError(code, message, op, retryAfterMs, { retryable: false });
    case ErrorCode.NOT_FOUND:
      return new NotFoundError(code, message, op, retryAfterMs, { retryable: false });
    default:
      return new GatewayError(code, message, op, retryAfterMs, { retryable: false });
  }
}

/** Không nhận được trả lời trong hạn. Lệnh đổi trạng thái: kết quả chưa rõ. */
export class RequestTimeoutError extends BznNetError {
  constructor(op: number, timeoutMs: number) {
    super(`op ${op}: không có trả lời sau ${timeoutMs} ms`, { retryable: true, outcomeUnknown: true });
  }
}

/** Kết nối rớt khi yêu cầu đang bay. Yêu cầu chỉ đọc được báo lỗi này (có thể thử lại), không tự gửi lại. */
export class ConnectionLostError extends BznNetError {
  constructor(message = "kết nối bị ngắt") {
    super(message, { retryable: true, outcomeUnknown: true });
  }
}

/** Chưa ở trạng thái `ready`: yêu cầu chưa rời máy, thử lại sau. */
export class NotConnectedError extends BznNetError {
  constructor(state: string) {
    super(`chưa sẵn sàng (trạng thái ${state})`, { retryable: true });
  }
}

/** `Connection.stop()` đã được gọi. */
export class ClosedError extends BznNetError {
  constructor() {
    super("kết nối đã dừng", { retryable: false, outcomeUnknown: true });
  }
}

/** Không lưu bền được lệnh (đầy bộ nhớ, bị chặn): lệnh KHÔNG được gửi. */
export class PersistError extends BznNetError {
  constructor(cause: unknown) {
    super(`không lưu được lệnh đang chờ: ${String(cause)}`, { retryable: false });
  }
}

/** Dùng lại một actionId cho lệnh khác nội dung. */
export class ActionMismatchError extends BznNetError {
  constructor(actionId: string) {
    super(`actionId ${actionId} đã dùng cho lệnh khác`, { retryable: false });
  }
}

/**
 * Kết nối đã xác thực sang tài khoản khác khi lệnh còn chờ. Lệnh vẫn nằm trong kho của tài khoản cũ (kết quả chưa rõ)
 * và chỉ được gửi lại khi chính tài khoản đó đăng nhập lại; kết quả lúc đó ra qua sự kiện `actionSettled`.
 */
export class AccountChangedError extends BznNetError {
  constructor() {
    super("đã đổi tài khoản; lệnh chờ ở lại kho của tài khoản trước", { retryable: false, outcomeUnknown: true });
  }
}
