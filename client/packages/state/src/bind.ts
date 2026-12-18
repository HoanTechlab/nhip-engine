import type { BalanceLike, BalanceStore } from "./balance-store.js";
import type { Int64Like } from "./int64.js";
import type { RoomSnapshotLike } from "./room-store.js";
import type { SessionStore } from "./session-store.js";

/**
 * Phần của `Connection` (`@bzn/net`) mà việc nối kho cần. Khai báo bằng kiểu cấu trúc nên `@bzn/state` không phụ
 * thuộc `@bzn/net`; `Connection` thoả giao diện này (test kiểm bằng kiểu và chạy thật).
 */
export interface BindableConnection {
  on(event: "state", handler: (e: { state: string }) => void): () => void;
  on(event: "authenticated", handler: (e: { userId: Int64Like; sessionId: string }) => void): () => void;
  on(event: "signedOut", handler: (e: unknown) => void): () => void;
  on(event: "disconnected", handler: (e: unknown) => void): () => void;
  on(event: "resumeFailed", handler: (e: unknown) => void): () => void;
  on(event: "gap", handler: (e: unknown) => void): () => void;
  on(event: "resumed", handler: (e: { resyncPending?: boolean }) => void): () => void;
  on(event: "roomSnapshot", handler: (e: { snapshot: RoomSnapshotLike }) => void): () => void;
  on(event: "balance", handler: (e: { balance: BalanceLike }) => void): () => void;
  on(event: "balances", handler: (e: { balances: readonly BalanceLike[] }) => void): () => void;
  on(
    event: "resynced",
    handler: (e: {
      balances: readonly BalanceLike[];
      balancesSkipped?: boolean;
      snapshots: readonly RoomSnapshotLike[];
      failedRooms?: readonly Int64Like[];
    }) => void,
  ): () => void;
  subscribe(op: number, handler: (e: { room: Int64Like; body: Uint8Array }) => void): () => void;
}

/** Phần của `RoomStore<E>` mà việc nối cần (không phụ thuộc kiểu sự kiện `E` của game). */
export interface RoomSink {
  applyEvent(roomId: Int64Like, body: Uint8Array): boolean;
  applySnapshot(snapshot: RoomSnapshotLike): boolean;
  markNeedsSync(): void;
  clearNeedsSync(): void;
  /** Bỏ phòng không vào lại được khi đồng bộ lại. */
  remove(roomId: Int64Like): void;
  /** Đổi tài khoản (hoặc đăng xuất: `undefined`) thì bỏ mọi phòng của người trước. */
  useAccount(userId: Int64Like | undefined): unknown;
}

export interface BindOptions {
  balances: BalanceStore;
  rooms?: RoomSink;
  session?: SessionStore;
  /** Mã lệnh (op) của các sự kiện phòng cần đưa vào `rooms` (do từng game khai báo). */
  roomEventOps?: readonly number[];
}

/**
 * Nối một kết nối với các kho:
 * - sự kiện số dư → `BalanceStore.applyEvent`;
 * - mất kết nối, resume thất bại, thiếu seq, `stop()` → `markNeedsSync` (số dư và phòng);
 * - `roomSnapshot` (vừa vào phòng), `resynced` (ảnh chụp số dư + phòng) và `balances` (lấy lại khi trở lại tiền cảnh) → `applySnapshot`;
 *   phòng trong `resynced.failedRooms` bị bỏ khỏi kho;
 * - `resumed` (gateway đã phát lại đúng phần lỡ) → `clearNeedsSync`, trừ khi còn một lượt đồng bộ lại đang nợ
 *   (`resyncPending`): khi đó cờ được xoá bởi `resynced`;
 * - trạng thái kết nối và phiên → `SessionStore`;
 * - `authenticated` → `useAccount` của kho số dư và kho phòng, TRƯỚC mọi số dư/ảnh chụp của phiên mới: đổi tài khoản
 *   thì dữ liệu của người trước bị bỏ (version của hai tài khoản không so với nhau được); `signedOut` → bỏ hết.
 * Trả hàm gỡ nối.
 */
export function bindConnection(conn: BindableConnection, opts: BindOptions): () => void {
  const { balances, rooms, session } = opts;
  const offs: (() => void)[] = [];
  const markStale = () => {
    balances.markNeedsSync();
    rooms?.markNeedsSync();
  };

  offs.push(
    conn.on("authenticated", (e) => {
      balances.useAccount(e.userId);
      rooms?.useAccount(e.userId);
    }),
  );
  offs.push(
    conn.on("signedOut", () => {
      balances.useAccount(undefined);
      rooms?.useAccount(undefined);
      session?.clear();
    }),
  );
  offs.push(conn.on("balance", (e) => balances.applyEvent(e.balance)));
  offs.push(conn.on("disconnected", markStale));
  offs.push(conn.on("resumeFailed", markStale));
  offs.push(conn.on("gap", markStale));
  offs.push(
    conn.on("state", (e) => {
      if (e.state === "stopped") markStale(); // không còn sự kiện nào tới: giá trị đang hiện có thể đã cũ
    }),
  );
  offs.push(
    conn.on("resumed", (e) => {
      if (e.resyncPending) return;
      balances.clearNeedsSync();
      rooms?.clearNeedsSync();
    }),
  );
  offs.push(conn.on("balances", (e) => balances.applySnapshot(e.balances)));
  if (rooms) offs.push(conn.on("roomSnapshot", (e) => rooms.applySnapshot(e.snapshot)));
  offs.push(
    conn.on("resynced", (e) => {
      if (!e.balancesSkipped) balances.applySnapshot(e.balances);
      if (rooms) {
        for (const s of e.snapshots) rooms.applySnapshot(s);
        for (const r of e.failedRooms ?? []) rooms.remove(r);
      }
    }),
  );
  if (session) {
    offs.push(conn.on("state", (e) => session.setStatus(e.state)));
    offs.push(conn.on("authenticated", (e) => session.setAuthenticated(e.userId, e.sessionId)));
  }
  if (rooms && opts.roomEventOps) {
    for (const op of opts.roomEventOps) offs.push(conn.subscribe(op, (e) => rooms.applyEvent(e.room, e.body)));
  }
  return () => {
    for (const off of offs) off();
  };
}
