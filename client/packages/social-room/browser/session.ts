import { Connection, createActionId, MemoryStorage } from "@bzn/net";
import type { RoomInvitation } from "@bzn/protocol";
import { mountWordChain } from "../example/word-chain.js";

export async function connect(
  url: string,
  token: string,
  nickname: string,
  roomId: bigint,
  ticket?: Pick<RoomInvitation, "roomId" | "invitationId" | "key">,
) {
  const conn = new Connection({
    urls: [url],
    getToken: async () => token,
    clientVersion: "sample-2",
    platform: "web",
    environment: "word-chain-test",
    storage: new MemoryStorage(),
    autoSyncBalances: false,
  });
  const states: string[] = [];
  conn.on("state", (e) => states.push(e.state));
  conn.start();
  const alarm = window.setTimeout(() => conn.stop(), 10000);
  try {
    await conn.whenReady();
  } catch {
    throw new Error(`Không vào được phòng qua cổng thử, các bước ${states.join(", ")}`);
  } finally {
    window.clearTimeout(alarm);
  }
  let invitation: RoomInvitation | undefined;
  const mounted = await mountWordChain(
    conn,
    document.body,
    {
      firstRoom: 6200n,
      roomCount: 2,
      requestId: createActionId(conn.serverNow()),
      nickname,
      roomId,
      inviteOnly: !roomId,
      ...(ticket ? { ticket } : {}),
    },
    (value) => {
      invitation = value;
    },
  );
  return {
    invitation: () =>
      invitation && { invitationId: invitation.invitationId, roomId: invitation.roomId, key: invitation.key },
    room: () => mounted.room.roomId,
    stop: () => {
      mounted.close();
      conn.stop();
    },
    state: async () => {
      const view = await mounted.room.view();
      return {
        turn: view.current?.turn,
        deadline: view.current?.turnDeadlineMs,
        membership: view.membershipId,
        secret: view.personalState.length,
        seats: view.members.filter((m) => m.seated).length,
        wallet: view.wallet,
      };
    },
  };
}
