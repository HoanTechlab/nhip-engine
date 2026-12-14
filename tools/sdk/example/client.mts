import { AppShell } from "@bzn/app-shell";
import { GameSessions } from "@bzn/game-sdk";
import { StateRoom, PROTOCOL_VERSION, type Connection } from "@bzn/net";
import { SessionSecrets } from "@bzn/platform";
import { StateOp } from "@bzn/protocol";
import { BalanceStore } from "@bzn/state";
import * as ui from "@bzn/ui-kit";

if (PROTOCOL_VERSION !== 2 || StateOp.COMMAND !== 4001 || !AppShell || !BalanceStore ||
    !GameSessions || !SessionSecrets || !Object.keys(ui).length) throw new Error("Thiếu giao diện ứng dụng");

export async function toggle(connection:Connection,roomId:bigint,actionId:string, index:number){
  if(!Number.isInteger(index)||index<0||index>7) throw new RangeError("Chỉ số đèn");
  const room=new StateRoom(connection,roomId);
  const initial=await room.join();
  return room.command(actionId,BigInt(initial.version),1,Uint8Array.of(index));
}
