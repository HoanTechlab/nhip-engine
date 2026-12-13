// Kiểm trên JavaScriptCore (engine của iOS) bằng Bun: chạy `bun run jsc/run.ts` (qua `pnpm test:jsc`).
// Phần 1: BigInt, DataView 64 bit, mã hoá/giải mã protobuf-es khớp byte với fixture dùng chung với Java.
// Phần 2: Connection + kho @bzn/state THẬT nối tới gateway Java thật bằng WebSocket của Bun, tới `ready`, số dư đúng.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { create, fromBinary, toBinary } from "@bufbuild/protobuf";
import { Connection, MemoryStorage } from "@bzn/net";
import { BalanceEventSchema, BalanceSchema, Currency, EnvelopeSchema, WalletOp } from "@bzn/protocol";
import { BalanceStore, bindConnection, SessionStore } from "@bzn/state";
import { Harness } from "../../net/test-integration/support/harness.js";

let failed = 0;
function check(name: string, ok: boolean, detail = ""): void {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}${detail ? `  ${detail}` : ""}`);
  if (!ok) failed++;
}

const bun = (globalThis as unknown as { Bun: { version: string; revision: string } }).Bun;
console.log(`Bun ${bun.version} (revision ${bun.revision})`);
console.log(`Bun chạy trên JavaScriptCore (WebKit); engine: ${process.versions.webkit ?? "không rõ"}`);

// --- Phần 1: engine ---
check("BigInt 2^53+1 chính xác", 2n ** 53n + 1n === 9007199254740993n && Number(2n ** 53n + 1n) === 2 ** 53);
const dv = new DataView(new ArrayBuffer(8));
dv.setBigUint64(0, 0xfedcba9876543210n);
check("DataView.getBigUint64", dv.getBigUint64(0) === 0xfedcba9876543210n);
dv.setBigInt64(0, -(2n ** 63n), true);
check("DataView.getBigInt64 (âm, little-endian)", dv.getBigInt64(0, true) === -(2n ** 63n));
check(
  "BigInt.asUintN/asIntN",
  BigInt.asUintN(64, -1n) === 2n ** 64n - 1n && BigInt.asIntN(64, 2n ** 63n) === -(2n ** 63n),
);

const fixtureHex = readFileSync(
  fileURLToPath(new URL("../../../../protocol/testdata/envelope_balance_event.hex", import.meta.url)),
  "utf8",
).trim();
const hex = (b: Uint8Array) => Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
const fixture = Uint8Array.from(fixtureHex.match(/../g)?.map((h) => Number.parseInt(h, 16)) ?? []);

const env = fromBinary(EnvelopeSchema, fixture);
const ev = fromBinary(BalanceEventSchema, env.body);
check(
  "giải mã fixture Java",
  env.op === WalletOp.BALANCE_EVENT &&
    env.seq === 42n &&
    ev.balance?.amount === 123_456_789_012n &&
    ev.balance?.version === 17n,
);
const enc = (amount: bigint) =>
  toBinary(
    EnvelopeSchema,
    create(EnvelopeSchema, {
      op: WalletOp.BALANCE_EVENT,
      seq: 42n,
      body: toBinary(
        BalanceEventSchema,
        create(BalanceEventSchema, {
          eventId: "019ae9a4-3c00-7000-8000-000000000001",
          balance: create(BalanceSchema, { currency: Currency.VIN, amount, epoch: 3n, version: 17n }),
        }),
      ),
    }),
  );
check("mã hoá cùng byte với fixture Java", hex(enc(123_456_789_012n)) === fixtureHex);
const big = 2n ** 53n + 1n;
const bigBytes = enc(big);
const back = fromBinary(BalanceEventSchema, fromBinary(EnvelopeSchema, bigBytes).body);
check("Balance 2^53+1 khứ hồi không mất bit", back.balance?.amount === big, `amount=${back.balance?.amount}`);
// Varint của 2^53+1 (đối chiếu độc lập, tay): 0x20000000000001 -> 80 80 80 80 80 80 80 10 01 ... tính bằng BigInt.
const varint = (n: bigint) => {
  const out: number[] = [];
  let v = n;
  while (v >= 0x80n) {
    out.push(Number(v & 0x7fn) | 0x80);
    v >>= 7n;
  }
  out.push(Number(v));
  return hex(Uint8Array.from(out));
};
const bal = toBinary(
  BalanceSchema,
  create(BalanceSchema, { currency: Currency.VIN, amount: big, epoch: 1n, version: 1n }),
);
check("byte của amount 2^53+1 đúng varint", hex(bal).includes(`10${varint(big)}`), `balance=${hex(bal)}`);

// --- Phần 2: kết nối thật ---
const h = await Harness.start();
try {
  const user = 4301;
  await h.setBalance(user, "VIN", 1234, false);
  await h.setBalance(user, "XU", 56, false);
  const conn = new Connection({
    urls: [h.url("A")],
    getToken: () => h.token(user),
    clientVersion: "jsc-1",
    platform: "bun-jsc",
    environment: "jsc-check",
    storage: new MemoryStorage(),
    backoffBaseMs: 40,
    backoffCapMs: 400,
    requestTimeoutMs: 5000,
  });
  const balances = new BalanceStore();
  const session = new SessionStore();
  bindConnection(conn, { balances, session });
  conn.start();
  await Promise.race([
    conn.whenReady(),
    new Promise((_, rej) => setTimeout(() => rej(new Error("hết giờ chờ ready")), 20_000)),
  ]);
  check("Connection tới ready qua WebSocket của Bun", conn.state === "ready");
  check(
    "số dư sau AUTH/đồng bộ đúng (VIN 1234 v2, XU 56 v1)",
    balances.current(Currency.VIN)?.amount === 1234n && balances.current(Currency.XU)?.amount === 56n,
  );
  await h.setBalance(user, "VIN", 2000, true);
  const t0 = Date.now();
  while (balances.current(Currency.VIN)?.amount !== 2000n && Date.now() - t0 < 10_000)
    await new Promise((r) => setTimeout(r, 20));
  check("sự kiện số dư đẩy tới (VIN 2000)", balances.current(Currency.VIN)?.amount === 2000n);
  check("phiên online", session.online.get() === true);
  conn.stop();
} catch (e) {
  check("kết nối thật tới harness", false, String(e));
} finally {
  await h.stop();
}

console.log(failed === 0 ? "JSC OK" : `JSC LỖI: ${failed} kiểm tra hỏng`);
process.exit(failed === 0 ? 0 : 1);
