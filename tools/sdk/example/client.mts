export { mountWordChain } from "./word-chain.mjs";
import { AppShell, type OpenRoom } from "@bzn/app-shell";
import { GameSessions } from "@bzn/game-sdk";
import { type HostedRoom, StateRoom, PROTOCOL_VERSION, InstantKit, RoundKit, TableKit, createActionId, type Connection } from "@bzn/net";
import { SessionSecrets } from "@bzn/platform";
import { Currency, StateOp, type RoomMatch, type RoundView } from "@bzn/protocol";
import { RoomCall, type CallState, type VoiceIssue } from "@bzn/voice";
import { BalanceStore } from "@bzn/state";
import * as ui from "@bzn/ui-kit";

if (PROTOCOL_VERSION !== 2 || StateOp.COMMAND !== 4001 || !AppShell || !BalanceStore ||
    !InstantKit || !RoundKit || !TableKit || !createActionId || !RoomCall || !GameSessions || !SessionSecrets || !Object.keys(ui).length) throw new Error("Thiếu giao diện ứng dụng");

export async function toggle(connection:Connection,roomId:bigint,actionId:string, index:number){
  if(!Number.isInteger(index)||index<0||index>7) throw new RangeError("Chỉ số đèn");
  const room=new StateRoom(connection,roomId);
  const initial=await room.join();
  return room.command(actionId,BigInt(initial.version),1,Uint8Array.of(index));
}

// Chỉ gọi từ thao tác chủ động của người chơi trong phòng đã vào.
export function buyTicket(room: OpenRoom, displayed: RoundView, selection: number, amount: bigint) {
  if (!room.active || !(room.client instanceof RoundKit)) throw new Error("Cần vào phòng theo ván");
  return room.client.submit(displayed, { amount, currency: Currency.VIN, selection });
}

export function playOnce(room: OpenRoom, amount: bigint, parameters: Uint8Array) {
  if (!room.active || !(room.client instanceof InstantKit)) throw new Error("Cần vào phòng tức thời");
  return room.client.submit({ amount, currency: Currency.VIN, parameters });
}

// Khởi tạo một lần trên trình duyệt. Khi đổi màn hình, gọi dispose() để giải phóng mic và loa.
export function voice(connection: Connection, changed: (state: CallState) => void, issue: (reason: VoiceIssue) => void) {
  return new RoomCall(connection, { changed, issue });
}

// Dùng lại mã thao tác và ảnh lượt đã quan sát nếu cần gửi lại sau khi mất phản hồi.
export function playWord(room: HostedRoom, turn: RoomMatch, actionId: string, word: string) {
  return room.playTurn(turn, actionId, 1, new TextEncoder().encode(word));
}
