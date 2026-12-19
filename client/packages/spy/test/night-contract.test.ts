import { create, toBinary } from "@bufbuild/protobuf";
import { RoomMatchSchema, RoomViewSchema } from "@bzn/protocol";
import { expect, it } from "vitest";

// Đối chứng cho SG-08. Dữ liệu do bộ thử tạo, chưa kích hoạt vai hay lệnh mới trên máy chủ.
function observe(viewer: bigint, choices: readonly bigint[], leakVersion = false) {
  const actor = 42n;
  const last = choices.at(-1);
  const turn = {
    moduleId: "night-fixture",
    match: 5n,
    turn: 2n,
    turnPlayer: 0n,
    turnDeadlineMs: 22000n,
    publicState: new Uint8Array([2]),
    players: [41n, 42n, 43n],
    version: 7n + BigInt(leakVersion ? choices.length : 0),
  };
  const own = viewer === actor && last !== undefined;
  const view = create(RoomViewSchema, {
    roomId: 18n,
    host: 41n,
    current: turn,
    personalState: own ? new TextEncoder().encode(String(last)) : new Uint8Array(),
  });
  return {
    frame: toBinary(RoomViewSchema, view),
    replay: toBinary(RoomMatchSchema, create(RoomMatchSchema, turn)),
    events: own ? choices.map((_, i) => i + 1) : [],
  };
}

it("đêm giả lập chỉ trả biên nhận cho người chọn, phát hiện cả thay đổi phiên bản ngoài ý muốn", () => {
  for (const viewer of [41n, 43n, 99n]) {
    const noAction = observe(viewer, []);
    expect(observe(viewer, [43n])).toEqual(noAction);
    expect(observe(viewer, [41n, 43n])).toEqual(noAction);
    expect(observe(viewer, [43n], true)).not.toEqual(noAction);
  }
  const owner = observe(42n, [41n, 43n]);
  expect(owner.events).toEqual([1, 2]);
  expect(owner.frame).not.toEqual(observe(42n, []).frame);
  expect(owner.replay).toEqual(observe(41n, []).replay);
});
