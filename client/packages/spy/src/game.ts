import { fromBinary } from "@bufbuild/protobuf";
import { type Connection, createActionId, type HostedRoom } from "@bzn/net";
import type { RoomMatch, RoomView } from "@bzn/protocol";
import { type Board, BoardSchema, HandSchema, Phase } from "./gen/bzn/spy/v1/spy_pb.js";

export { type Board, type Hand, Outcome, Phase } from "./gen/bzn/spy/v1/spy_pb.js";
export const boardOf = (match: Pick<RoomMatch, "publicState">) => fromBinary(BoardSchema, match.publicState);
export const handOf = (view: RoomView) =>
  view.personalState.length ? fromBinary(HandSchema, view.personalState) : undefined;
export function roleSummary(board: Board) {
  const { citizenCount, spyCount, whiteCount } = board;
  if (!spyCount) return "";
  return `${citizenCount + spyCount + whiteCount} người chơi · ${citizenCount} Dân · ${spyCount} Gián điệp · ${whiteCount} Mr. White`;
}
export const seats = (view: RoomView) => view.members.filter((m) => m.seated).sort((a, b) => a.seat - b.seat);
export function freeSeat(view: RoomView) {
  const occupied = new Set(seats(view).map((m) => m.seat));
  return Array.from({ length: view.capacity }, (_, i) => i).find((i) => !occupied.has(i));
}
export function choices(board: Board, me: bigint) {
  if (![Phase.VOTE, Phase.RUNOFF].includes(board.phase) || !board.active.includes(me)) return [];
  return board.candidates.filter((id) => id !== me);
}
export function move(
  room: HostedRoom,
  connection: Connection,
  match: RoomMatch,
  action:
    | { clue: string }
    | { vote: bigint }
    | { pass: true }
    | { readyToVote: true }
    | { cancelVote: true }
    | { guess: string },
) {
  const [code, data] =
    "clue" in action
      ? ([1, action.clue] as const)
      : "vote" in action
        ? ([2, String(action.vote)] as const)
        : "guess" in action
          ? ([6, action.guess] as const)
          : (["pass" in action ? 3 : "readyToVote" in action ? 4 : 5, ""] as const);
  return room.playTurn(match, createActionId(connection.serverNow()), code, new TextEncoder().encode(data));
}
