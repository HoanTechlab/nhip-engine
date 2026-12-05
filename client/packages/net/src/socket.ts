/** Phần tối thiểu của WebSocket mà `Connection` dùng; trùng với WebSocket của trình duyệt, Node 22+ và Cocos. */
export interface SocketLike {
  binaryType: string;
  send(data: Uint8Array): void;
  close(code?: number, reason?: string): void;
  onopen: ((event: unknown) => void) | null;
  onmessage: ((event: { data: unknown }) => void) | null;
  onclose: ((event: { code?: number; reason?: string }) => void) | null;
  onerror: ((event: unknown) => void) | null;
}

export type SocketFactory = (url: string) => SocketLike;

/** Mặc định: `globalThis.WebSocket` (không thêm phụ thuộc). Token không bao giờ nằm trên URL. */
export const defaultSocketFactory: SocketFactory = (url) => {
  const Ctor = (globalThis as unknown as { WebSocket?: new (url: string) => SocketLike }).WebSocket;
  if (!Ctor) throw new Error("globalThis.WebSocket không có: truyền socketFactory");
  return new Ctor(url);
};

export interface Timers {
  setTimeout(fn: () => void, ms: number): unknown;
  clearTimeout(handle: unknown): void;
}

/** Tra `globalThis.setTimeout` mỗi lần gọi, nên fake timer của test (và polyfill của engine) hoạt động. */
export const defaultTimers: Timers = {
  setTimeout: (fn, ms) => globalThis.setTimeout(fn, ms),
  clearTimeout: (handle) => globalThis.clearTimeout(handle as ReturnType<typeof setTimeout>),
};
