import { expect, it } from "vitest";
import { decode, encode } from "../src/codec.js";

it("khung tiếng độc lập, khôi phục được tín hiệu và bỏ qua gói hỏng", () => {
  const input = Float32Array.from({ length: 1280 }, (_, i) => 0.66 * Math.sin((2 * Math.PI * i * 440) / 16000));
  const packet = encode(input);
  expect(packet.length).toBe(643);
  const out = decode(packet);
  if (!out) throw new Error("Mất tiếng");
  const error = out.reduce((e, v, i) => e + (v - (input[i] ?? 0)) ** 2, 0) / out.length;
  expect(Math.sqrt(error)).toBeLessThan(0.03);
  expect(decode(packet.subarray(1))).toBeUndefined();
  packet[2] = 89;
  expect(decode(packet)).toBeUndefined();
  const quiet = decode(encode(new Float32Array(1280)));
  expect(quiet?.every((v) => Math.abs(v) < 0.002)).toBe(true);
});
