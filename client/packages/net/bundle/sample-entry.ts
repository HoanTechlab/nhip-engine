// Mục vào mẫu cho phép đo ngân sách bundle (kế hoạch 7.4: bundle sảnh < 2 MB nén): kéo vào đúng phần mà một app sảnh
// dùng của @bzn/net + @bzn/state + @bzn/protocol. Không phải mã chạy thật.
import { Currency, SystemOp, WalletOp } from "@bzn/protocol";
import { BalanceStore, bindConnection, effect, RoomStore, SessionStore } from "@bzn/state";
import { Connection } from "../src/index.js";

export function createLobbyClient(urls: string[], getToken: () => Promise<string>, environment: string) {
  const conn = new Connection({ urls, getToken, clientVersion: "sample", platform: "web", environment });
  const balances = new BalanceStore();
  const session = new SessionStore();
  const rooms = new RoomStore<Uint8Array>((body) => ({ version: BigInt(body[0] ?? 0), event: body }));
  bindConnection(conn, { balances, rooms, session, roomEventOps: [2101] });
  effect(() => {
    // Giữ cho tree-shaking không bỏ phần đọc kho.
    const vin = balances.balance(Currency.VIN).get();
    document.title = `${session.status.get()} ${vin?.amount ?? ""}`;
  });
  return { conn, balances, rooms, session, ops: { SystemOp, WalletOp } };
}
