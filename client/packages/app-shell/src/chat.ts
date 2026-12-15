import type { Lobby } from "@bzn/net";
import type { RoomChatEvent } from "@bzn/protocol";
import { batch, effect, type ReadSignal, signal } from "@bzn/state";

export interface ChatChannel {
  readonly room: bigint;
  readonly messages: ReadSignal<readonly RoomChatEvent[]>;
  readonly moderator: ReadSignal<boolean>;
  readonly muted: ReadSignal<boolean>;
  readonly historyError: ReadSignal<unknown>;
}

/** Một đăng ký cho mỗi kênh. Đọc lịch sử sau khi đăng ký để không hở khoảng giữa hai bước. */
export function openChat(lobby: Pick<Lobby, "watchChat" | "history">, room: bigint, enabled: () => boolean) {
  const messages = signal<readonly RoomChatEvent[]>([]);
  const moderator = signal(false);
  const muted = signal(false);
  const historyError = signal<unknown>(undefined);
  const channel: ChatChannel = { room, messages, moderator, muted, historyError };
  const seen = new Map<bigint, RoomChatEvent>();
  let discardedThrough = BigInt(0);
  let generation = 0;
  let online = false;

  function merge(events: readonly RoomChatEvent[]) {
    for (const e of events) {
      const id = BigInt(e.messageId);
      if (BigInt(e.roomId) !== room || id <= discardedThrough || seen.get(id)?.removed) continue;
      seen.set(id, e);
    }
    const ids = [...seen.keys()].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
    const visible: RoomChatEvent[] = [];
    // Giữ dấu thu hồi kể cả khi nó đến trước tin gốc hoặc trước phản hồi lịch sử.
    // Bỏ hẳn phần cũ, không kéo nó trở lại khi một tin mới hơn bị gỡ.
    for (let i = ids.length - 1; i >= 0; i--) {
      const id = ids[i];
      if (id === undefined) continue;
      const item = seen.get(id);
      if (i < ids.length - 100 || visible.length === 50) {
        if (id > discardedThrough) discardedThrough = id;
        seen.delete(id);
      } else if (item && !item.removed) {
        visible.push(item);
      }
    }
    messages.set(visible.reverse());
  }

  function clear() {
    generation++;
    seen.clear();
    discardedThrough = BigInt(0);
    batch(() => {
      messages.set([]);
      moderator.set(false);
      muted.set(false);
      historyError.set(undefined);
    });
  }

  const unwatch = lobby.watchChat(room, (event) => {
    if (online) merge([event]);
  });
  async function load(current: number) {
    try {
      const page = await lobby.history(room);
      if (generation !== current) return;
      batch(() => {
        moderator.set(page.moderator);
        muted.set(page.muted);
        merge(page.messages);
      });
    } catch (error) {
      if (generation === current) historyError.set(error);
    }
  }
  const stop = effect(() => {
    const ready = enabled();
    if (ready === online) return;
    online = ready;
    clear();
    if (online) void load(generation);
  });
  return {
    channel,
    close() {
      online = false;
      stop();
      unwatch();
      clear();
    },
  };
}
