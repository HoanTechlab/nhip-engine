/**
 * Lùi theo cấp số nhân với "full jitter": chờ ngẫu nhiên đều trong [0, min(cap, base * 2^attempt)).
 * `random` trả số trong [0, 1); tiêm vào để test tất định.
 */
export function backoffDelay(attempt: number, baseMs: number, capMs: number, random: () => number): number {
  const ceiling = Math.min(capMs, baseMs * 2 ** Math.min(attempt, 30));
  return Math.floor(random() * ceiling);
}
