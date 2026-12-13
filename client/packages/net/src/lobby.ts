import { create, toBinary } from "@bufbuild/protobuf";
import {
  LobbyListRequestSchema,
  LobbyListResponseSchema,
  type LobbyRoom,
  type RoomChatEvent,
  RoomChatEventSchema,
  RoomChatRequestSchema,
  SystemOp,
} from "@bzn/protocol";
import type { Connection } from "./connection.js";
import type { AppConfig } from "./signed-config.js";

export type ListedRoom = LobbyRoom & { readonly gameName: string };
export interface LobbySnapshot {
  readonly rooms: readonly ListedRoom[];
  readonly onlinePlayers: number;
}

/** Dùng cùng kết nối với ví và các phòng. Truyền cấu hình đã qua verifyAppConfig. */
export class Lobby {
  private readonly names: ReadonlyMap<string, string>;

  constructor(
    private readonly connection: Connection,
    private readonly config: AppConfig,
  ) {
    this.names = new Map(config.games.map(({ id, name }) => [id, name]));
  }

  async list(): Promise<LobbySnapshot> {
    const owner = this.connection.pendingOwner;
    if (!owner) throw new Error("Chưa xác thực người chơi");
    const rooms: ListedRoom[] = [];
    let afterRoomId = BigInt(0);
    for (;;) {
      this.ensureValid();
      const page = await this.connection.requestMessage(
        SystemOp.LOBBY_LIST,
        LobbyListRequestSchema,
        { afterRoomId },
        LobbyListResponseSchema,
      );
      this.ensureValid();
      if (owner.userId !== this.connection.pendingOwner?.userId) throw new Error("Đã đổi tài khoản");
      let last = afterRoomId;
      for (const room of page.rooms) {
        const id = BigInt(room.roomId);
        if (id <= last) throw new Error("Danh mục phòng sai thứ tự");
        last = id;
        const gameName = this.names.get(room.moduleId);
        if (gameName !== undefined) rooms.push({ ...room, gameName });
      }
      if (!BigInt(page.nextAfterRoomId)) return { rooms, onlinePlayers: page.onlinePlayers };
      if (last <= afterRoomId || last !== BigInt(page.nextAfterRoomId)) throw new Error("Trang phòng không hợp lệ");
      afterRoomId = last;
    }
  }

  async chat(room: bigint, text: string): Promise<void> {
    const body = toBinary(RoomChatRequestSchema, create(RoomChatRequestSchema, { text }));
    await this.connection.request(SystemOp.ROOM_CHAT, body, { room });
  }

  watchChat(room: bigint, listener: (event: RoomChatEvent) => void): () => void {
    return this.connection.subscribeMessage(SystemOp.CHAT_EVENT, RoomChatEventSchema, (event, frame) => {
      if (BigInt(frame.room) === room && BigInt(event.roomId) === room && this.connection.joinedRooms.includes(room)) {
        listener(event);
      }
    });
  }

  private ensureValid(): void {
    if (this.config.expiresAtMs <= this.connection.serverNow()) throw new Error("Cấu hình sảnh hết hạn");
  }
}
