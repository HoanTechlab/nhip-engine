import { fromBinary } from "@bufbuild/protobuf";
import { Currency, InstantOp, RoundActionSchema, RoundOp, SpinRequestSchema } from "@bzn/protocol";
import { afterEach, expect, it, vi } from "vitest";
import { createActionId, InstantKit, RoundKit } from "../src/index.js";
import { makeRig, tick } from "./support/rig.js";

afterEach(() => vi.useRealTimers());

const choice = { amount: 10n, currency: Currency.VIN, selection: 17 };
async function joined() {
  vi.useFakeTimers();
  const rig = makeRig();
  const conn = rig.make();
  conn.start();
  await tick();
  const start = Promise.all([conn.joinRoom(7n), conn.joinRoom(8n)]);
  await tick();
  await start;
  return { rig, conn };
}

it("giữ đúng mã và lựa chọn sau khi mất phản hồi, chặn bấm lần hai cùng phòng", async () => {
  const { rig, conn } = await joined();
  const kit = new InstantKit(conn, 7n);
  rig.a.failNext(InstantOp.SPIN_WITH_PARAMETERS, { kind: "executeThenUnknown" });
  const parameters = Uint8Array.of(2);
  const first = kit.submit({ ...choice, parameters });
  parameters.fill(3);
  const key = kit.pendingActionId;
  await tick();
  expect(key).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
  await expect(new InstantKit(conn, 7n).submit(choice)).rejects.toThrow("Đang chờ");
  const other = new InstantKit(conn, 8n).submit(choice);
  await tick(5000);
  await Promise.all([first, other]);
  const spins = rig.net.world.commandLog.filter((c) => c.op === InstantOp.SPIN_WITH_PARAMETERS);
  expect(spins).toHaveLength(2);
  for (const spin of spins)
    expect(fromBinary(SpinRequestSchema, spin.body)).toMatchObject({ actionId: key, parameters: Uint8Array.of(2) });
  expect(kit.pendingActionId).toBeUndefined();
  conn.stop();
});

it("ràng buộc ván hiển thị, kiểm giờ đóng, cửa và mức trước khi gọi mạng", async () => {
  const { rig, conn } = await joined();
  const kit = new RoundKit(conn, 7n);
  const view = { round: 6n, betsOpen: true, betClosesAtMs: BigInt(Math.floor(conn.serverNow())) + 500n };
  await expect(kit.submit({ ...view, betsOpen: false }, choice)).rejects.toThrow();
  await expect(kit.submit(view, { ...choice, amount: 2n ** 63n })).rejects.toThrow();
  await expect(kit.submit(view, { ...choice, selection: 2 ** 31 })).rejects.toThrow();
  await expect(kit.submit(view, { ...choice, currency: Currency.UNSPECIFIED })).rejects.toThrow();
  const ticket = kit.submit(view, choice);
  const key = kit.pendingActionId;
  view.round++;
  await tick(600);
  await ticket;
  await expect(kit.submit(view, choice)).rejects.toThrow("Ván đã đóng");
  const log = rig.net.world.commandLog.filter((c) => c.op === RoundOp.BET);
  expect(log).toHaveLength(1);
  expect(fromBinary(RoundActionSchema, log[0]?.body ?? new Uint8Array())).toMatchObject({
    ...choice,
    round: 6n,
    actionId: key,
  });
  conn.stop();
});

it("không cắt ngắn giờ không hợp lệ khi tạo mã", () => {
  expect(createActionId(0x123456789abc).slice(0, 13)).toBe("12345678-9abc");
  for (const invalid of [0, -1, NaN, 2 ** 48]) expect(() => createActionId(invalid)).toThrow();
});
