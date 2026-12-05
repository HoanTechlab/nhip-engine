/** Bộ phát sự kiện có kiểu. Lỗi trong một handler không làm hỏng kết nối: được báo qua `onHandlerError`. */
export class Emitter<M extends object> {
  private readonly handlers = new Map<keyof M, Set<(payload: never) => void>>();

  constructor(private readonly onHandlerError: (error: unknown) => void) {}

  on<K extends keyof M>(event: K, handler: (payload: M[K]) => void): () => void {
    let set = this.handlers.get(event);
    if (!set) {
      set = new Set();
      this.handlers.set(event, set);
    }
    set.add(handler as (payload: never) => void);
    return () => {
      set.delete(handler as (payload: never) => void);
    };
  }

  emit<K extends keyof M>(event: K, payload: M[K]): void {
    const set = this.handlers.get(event);
    if (!set) return;
    for (const handler of [...set]) {
      try {
        (handler as (p: M[K]) => void)(payload);
      } catch (e) {
        this.onHandlerError(e);
      }
    }
  }
}
