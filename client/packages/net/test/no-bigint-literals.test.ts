import { readdirSync, readFileSync, statSync } from "node:fs";
import { createRequire } from "node:module";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

// ADR-0015: literal BigInt (`1n`) không hạ cấp được xuống ES2019 trở xuống. Trình biên dịch của engine (Cocos 3.8) có
// thể hạ cấp mã; gọi `BigInt(1)` thì không bị chặn bởi cú pháp. Test này giữ cho mã chạy trong app (net, state, mã
// sinh protobuf, runtime protobuf-es) không chứa literal BigInt. Test của repo thì được dùng.

const here = dirname(fileURLToPath(import.meta.url));
const require = createRequire(import.meta.url);

function walk(dir: string, out: string[] = []): string[] {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) walk(p, out);
    else if (/\.(ts|js|mjs)$/.test(name) && !name.endsWith(".d.ts")) out.push(p);
  }
  return out;
}

/** Bỏ chú thích và chuỗi rồi tìm literal BigInt. */
function bigintLiterals(source: string): string[] {
  const code = source
    .replace(/\/\*[\s\S]*?\*\//g, " ")
    .replace(/(^|[^:"'`\\])\/\/.*$/gm, "$1")
    .replace(/"(?:[^"\\\n]|\\.)*"|'(?:[^'\\\n]|\\.)*'|`(?:[^`\\]|\\.)*`/g, '""');
  return [...code.matchAll(/(?<![\w.$])\d[\d_]*n(?![\w$])/g)].map((m) => m[0]);
}

function scan(dir: string): Record<string, string[]> {
  const hits: Record<string, string[]> = {};
  for (const file of walk(dir)) {
    const found = bigintLiterals(readFileSync(file, "utf8"));
    if (found.length > 0) hits[file] = found;
  }
  return hits;
}

describe("không có literal BigInt trong mã chạy trong app", () => {
  it("bộ dò bắt được literal và bỏ qua chú thích/chuỗi", () => {
    expect(bigintLiterals("const a = 1n; const b = 0x10n;")).toEqual(["1n"]);
    expect(bigintLiterals("// 0n\n/* 5n */ const s = '7n'; foo(BigInt(1)); x.n1; a1n;")).toEqual([]);
  });

  it("@bzn/net, @bzn/state", () => {
    expect(scan(join(here, "../src"))).toEqual({});
    expect(scan(join(here, "../../state/src"))).toEqual({});
  });

  it("mã sinh từ .proto (@bzn/protocol)", () => {
    expect(scan(join(here, "../../protocol/src"))).toEqual({});
  });

  it("runtime @bufbuild/protobuf (bản dùng thật)", () => {
    const entry = require.resolve("@bufbuild/protobuf");
    const dist = dirname(entry); // .../dist/cjs hoặc dist/esm
    const esm = join(dist, "..", "esm");
    expect(walk(esm).length).toBeGreaterThan(20); // đảm bảo thật sự có file để quét
    expect(scan(esm)).toEqual({});
  });
});
