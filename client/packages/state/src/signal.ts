// Signal tối giản (đồng bộ, không phụ thuộc gì): signal, computed, effect, watch, batch.
// Quy ước: không dùng literal BigInt (`1n`) trong mã gói này, vì trình biên dịch của engine có thể hạ cấp mã
// xuống ES5/ES2015 và literal BigInt không hạ cấp được (xem ADR-0015).

export interface ReadSignal<T> {
  /** Đọc giá trị và đăng ký phụ thuộc nếu đang chạy trong computed/effect. */
  get(): T;
  /** Đọc giá trị, không đăng ký phụ thuộc. */
  peek(): T;
}

export interface Signal<T> extends ReadSignal<T> {
  set(value: T): void;
  update(fn: (current: T) => T): void;
}

interface Observer {
  markDirty(): void;
}

interface Source {
  readonly observers: Set<Observer>;
}

interface Collector {
  sources: Set<Source>;
}

let collector: Collector | null = null;
let batchDepth = 0;
const queuedEffects = new Set<EffectNode>();

function track(source: Source): void {
  collector?.sources.add(source);
}

function propagate(source: Source): void {
  batchDepth++;
  try {
    for (const observer of [...source.observers]) observer.markDirty();
  } finally {
    batchDepth--;
    if (batchDepth === 0) flushEffects();
  }
}

function flushEffects(): void {
  // Giới hạn vòng lặp để một effect tự ghi vào signal của chính nó không treo ứng dụng.
  for (let round = 0; round < 100 && queuedEffects.size > 0; round++) {
    const batch = [...queuedEffects];
    queuedEffects.clear();
    for (const effectNode of batch) effectNode.run();
  }
  if (queuedEffects.size > 0) {
    queuedEffects.clear();
    throw new Error("effect không ổn định sau 100 vòng (vòng lặp cập nhật)");
  }
}

/** Gộp nhiều lần ghi: effect chỉ chạy một lần khi batch ngoài cùng kết thúc. */
export function batch<T>(fn: () => T): T {
  batchDepth++;
  try {
    return fn();
  } finally {
    batchDepth--;
    if (batchDepth === 0) flushEffects();
  }
}

class SignalNode<T> implements Signal<T>, Source {
  readonly observers = new Set<Observer>();
  constructor(
    private value: T,
    private readonly equals: (a: T, b: T) => boolean,
  ) {}

  get(): T {
    track(this);
    return this.value;
  }

  peek(): T {
    return this.value;
  }

  set(next: T): void {
    if (this.equals(this.value, next)) return;
    this.value = next;
    propagate(this);
  }

  update(fn: (current: T) => T): void {
    this.set(fn(this.value));
  }
}

export function signal<T>(initial: T, options?: { equals?: (a: T, b: T) => boolean }): Signal<T> {
  return new SignalNode(initial, options?.equals ?? Object.is);
}

class ComputedNode<T> implements ReadSignal<T>, Source, Observer {
  readonly observers = new Set<Observer>();
  private sources = new Set<Source>();
  private dirty = true;
  private value: T | undefined;
  constructor(private readonly fn: () => T) {}

  markDirty(): void {
    if (this.dirty) return;
    this.dirty = true;
    propagate(this);
  }

  private recompute(): void {
    for (const source of this.sources) source.observers.delete(this);
    const own: Collector = { sources: new Set() };
    const outer = collector;
    collector = own;
    try {
      this.value = this.fn();
    } finally {
      collector = outer;
    }
    this.sources = own.sources;
    for (const source of this.sources) source.observers.add(this);
    this.dirty = false;
  }

  get(): T {
    track(this);
    if (this.dirty) this.recompute();
    return this.value as T;
  }

  peek(): T {
    if (this.dirty) this.recompute();
    return this.value as T;
  }
}

/** Giá trị suy ra, tính lười và nhớ kết quả cho tới khi một phụ thuộc đổi. */
export function computed<T>(fn: () => T): ReadSignal<T> {
  return new ComputedNode(fn);
}

class EffectNode implements Observer {
  private sources = new Set<Source>();
  private disposed = false;
  constructor(private readonly fn: () => void) {}

  markDirty(): void {
    if (this.disposed) return;
    queuedEffects.add(this);
    if (batchDepth === 0) flushEffects();
  }

  run(): void {
    if (this.disposed) return;
    for (const source of this.sources) source.observers.delete(this);
    const own: Collector = { sources: new Set() };
    const outer = collector;
    collector = own;
    try {
      this.fn();
    } finally {
      collector = outer;
    }
    this.sources = own.sources;
    for (const source of this.sources) source.observers.add(this);
  }

  dispose(): void {
    this.disposed = true;
    for (const source of this.sources) source.observers.delete(this);
    this.sources.clear();
    queuedEffects.delete(this);
  }
}

/** Chạy ngay một lần, rồi chạy lại mỗi khi một signal đã đọc đổi. Trả hàm huỷ. */
export function effect(fn: () => void): () => void {
  const node = new EffectNode(fn);
  node.run();
  return () => node.dispose();
}

/** Gọi `listener` mỗi khi giá trị của `source` đổi (không gọi ngay lần đầu). Trả hàm huỷ. */
export function watch<T>(source: ReadSignal<T>, listener: (value: T, previous: T) => void): () => void {
  let previous = source.peek();
  let first = true;
  return effect(() => {
    const value = source.get();
    if (first) {
      first = false;
      return;
    }
    const before = previous;
    previous = value;
    // Đọc trong listener không được tạo phụ thuộc mới.
    const outer = collector;
    collector = null;
    try {
      listener(value, before);
    } finally {
      collector = outer;
    }
  });
}
