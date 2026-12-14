/** Một bộ điều khiển trong ứng dụng dùng các hàm join/leave của @bzn/net hoặc trò riêng. */
export interface RoomClient<T> {
  readonly roomId: bigint;
  join(): Promise<T>;
  leave(): Promise<void>;
}

export interface RoomScope {
  readonly active: boolean;
  /** Trả hàm huỷ sớm. Mọi đăng ký còn lại tự huỷ khi đóng phiên phòng. */
  subscribe(start: () => () => void): () => void;
  leave(): Promise<void>;
}

interface Entry<T> {
  ready: Promise<T>;
  closing: Promise<void> | undefined;
  leave(): Promise<void>;
}

/** Mỗi kết nối sở hữu một bộ quản lý. Hai phòng khác nhau không phải chờ nhau. */
export class GameSessions<T> {
  private readonly entries = new Map<bigint, Entry<T>>();
  private closed = false;

  enter<S>(client: RoomClient<S>, bind: (scope: RoomScope, initial: S) => T): Promise<T> {
    if (this.closed) return Promise.reject(new Error("Phiên đã đóng"));
    const id = client.roomId;
    const current = this.entries.get(id);
    if (current) return current.closing ? current.closing.then(() => this.enter(client, bind)) : current.ready;
    const subscriptions = new Set<() => void>();
    const scope: RoomScope = {
      get active() {
        return !entry.closing;
      },
      subscribe(start) {
        if (!scope.active) throw new Error("Đã rời phòng");
        const stop = start();
        if (!scope.active) {
          stop();
          throw new Error("Đã rời phòng");
        }
        const off = () => {
          if (subscriptions.delete(off)) stop();
        };
        subscriptions.add(off);
        return off;
      },
      leave: () => entry.leave(),
    };
    const joined = Promise.resolve().then(() => client.join());
    const entry: Entry<T> = {
      closing: undefined,
      ready: joined
        .then((initial) => {
          if (!scope.active) throw new Error("Đã rời phòng");
          const handle = bind(scope, initial);
          if (!scope.active) throw new Error("Đã rời phòng");
          return handle;
        })
        .catch(async (error) => {
          await entry.leave().catch(() => undefined);
          throw error;
        }),
      leave: () => {
        if (entry.closing) return entry.closing;
        const failures: unknown[] = [];
        entry.closing = joined
          .catch(() => undefined)
          .then(async () => {
            try {
              await client.leave();
            } finally {
              this.entries.delete(id);
            }
            if (failures.length) throw new AggregateError(failures, "Không huỷ được đăng ký");
          });
        for (const off of subscriptions) {
          try {
            off();
          } catch (error) {
            failures.push(error);
          }
        }
        return entry.closing;
      },
    };
    this.entries.set(id, entry);
    return entry.ready;
  }

  leave(room: bigint): Promise<void> {
    return this.entries.get(room)?.leave() ?? Promise.resolve();
  }

  async close(): Promise<void> {
    this.closed = true;
    const results = await Promise.allSettled(Array.from(this.entries.values(), (entry) => entry.leave()));
    const errors = results.flatMap((result) => (result.status === "rejected" ? [result.reason] : []));
    if (errors.length) throw new AggregateError(errors, "Không đóng được một số phòng");
  }
}
