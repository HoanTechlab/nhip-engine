// Đo bundle mẫu (sảnh) bằng Vite/Rolldown đã có trong lockfile: ES2020, minify, in kích thước thô/gzip/brotli và
// cây phần chiếm nhiều nhất. Chạy: pnpm --filter @bzn/net bundle:size

import { fileURLToPath } from "node:url";
import { brotliCompressSync, gzipSync } from "node:zlib";
import { build } from "vite";

const root = fileURLToPath(new URL("..", import.meta.url));
const entry = fileURLToPath(new URL("../bundle/sample-entry.ts", import.meta.url));

const result = await build({
  root,
  configFile: false,
  logLevel: "silent",
  build: {
    write: false,
    minify: true,
    target: "es2020",
    lib: { entry, formats: ["es"], fileName: "sample" },
    rollupOptions: { output: { codeSplitting: false } },
  },
});

const outputs = Array.isArray(result) ? result.flatMap((r) => r.output) : result.output;
const chunk = outputs.find((o) => o.type === "chunk");
if (!chunk) throw new Error("không có chunk");
const code = Buffer.from(chunk.code, "utf8");
const gz = gzipSync(code, { level: 9 }).length;
const br = brotliCompressSync(code).length;

const groups = new Map();
for (const [id, mod] of Object.entries(chunk.modules)) {
  let key;
  const nm = id.match(/@bufbuild\/protobuf\/dist\/esm\/(.*)$/);
  if (nm) key = `@bufbuild/protobuf/${nm[1].split("/")[0].replace(/\.js$/, "")}`;
  else if (id.includes("/packages/protocol/")) key = "@bzn/protocol (mã sinh)";
  else if (id.includes("/packages/net/")) key = `@bzn/net/${id.split("/src/")[1] ?? id.split("/bundle/")[1]}`;
  else if (id.includes("/packages/state/")) key = `@bzn/state/${id.split("/src/")[1] ?? id}`;
  else key = id;
  groups.set(key, (groups.get(key) ?? 0) + mod.renderedLength);
}
const totalRendered = [...groups.values()].reduce((a, b) => a + b, 0);
const byPackage = new Map();
for (const [key, size] of groups) {
  const pkg = key.startsWith("@bufbuild/protobuf")
    ? "@bufbuild/protobuf"
    : key
        .split("/")
        .slice(0, 2)
        .join("/")
        .replace(/\/(src|bundle).*$/, "");
  byPackage.set(pkg, (byPackage.get(pkg) ?? 0) + size);
}

const kb = (n) => `${(n / 1024).toFixed(1)} KB`;
console.log(
  `target=es2020 minify=true  thô=${kb(code.length)} (${code.length} B)  gzip=${kb(gz)} (${gz} B)  brotli=${kb(br)} (${br} B)`,
);
console.log("\nTheo gói (kích thước đã tree-shake, trước khi minify; tỉ lệ trên tổng):");
for (const [pkg, size] of [...byPackage].sort((a, b) => b[1] - a[1])) {
  console.log(
    `  ${pkg.padEnd(34)} ${kb(size).padStart(10)}  ${((size / totalRendered) * 100).toFixed(1).padStart(5)}%`,
  );
}
console.log("\nCây các module lớn nhất:");
for (const [key, size] of [...groups].sort((a, b) => b[1] - a[1]).slice(0, 14)) {
  console.log(`  ${key.padEnd(52)} ${kb(size).padStart(10)}`);
}
console.log(
  `\nNgân sách kế hoạch 7.4: bundle sảnh < 2 MB (nén) = 2097152 B; lõi này dùng ${((gz / 2097152) * 100).toFixed(2)}% (gzip).`,
);
