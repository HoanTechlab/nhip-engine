import { create, toBinary } from "@bufbuild/protobuf";
import { RoomViewSchema } from "@bzn/protocol";
import { expect, it } from "vitest";
import { hints, suggest, suspect } from "../dev/bots.js";
import { boardOf, choices, freeSeat, handOf, Phase, seats } from "../src/game.js";
import { BoardSchema, ClueSchema, HandSchema } from "../src/gen/bzn/spy/v1/spy_pb.js";

it("giữ mã người chơi 64 bit, chỉ ghế đang chơi được bầu và không bầu chính mình", () => {
  const me = 9007199254740993n;
  const other = me + 1n;
  const board = create(BoardSchema, { phase: Phase.RUNOFF, active: [me, other, 5n], candidates: [other, me] });
  const publicState = toBinary(BoardSchema, board);
  expect(choices(boardOf({ publicState }), me)).toEqual([other]);
  expect(choices(board, 5n)).toEqual([other, me]);
  expect(choices(board, 7n)).toEqual([]);
  board.phase = Phase.CLUE;
  expect(choices(board, me)).toEqual([]);
});
it("chỗ trống bỏ qua khán giả, bài riêng chỉ xuất hiện khi máy chủ gửi", () => {
  const view = create(RoomViewSchema, {
    capacity: 3,
    members: [
      { userId: 2n, seated: true, seat: 2 },
      { userId: 3n, seated: false },
      { userId: 4n, seated: true, seat: 0 },
    ],
  });
  expect(freeSeat(view)).toBe(1);
  expect(seats(view).map((s) => s.userId)).toEqual([4n, 2n]);
  expect(handOf(view)).toBeUndefined();
  view.personalState = toBinary(HandSchema, create(HandSchema, { word: "Thư viện", votedFor: 2n }));
  expect(handOf(view)).toMatchObject({ word: "Thư viện", votedFor: 2n });
});
it("máy có gợi ý riêng, không lặp gợi ý đã phát và không lộ từ", () => {
  expect(Object.keys(hints).length).toBe(36);
  for (const word of Object.keys(hints)) {
    const board = create(BoardSchema);
    for (let i = 0; i < 6; i++) {
      const text = suggest(word, board);
      if (!text) throw new Error("Thiếu gợi ý");
      expect(text.length).toBeLessThanOrEqual(60);
      expect(text.toLowerCase()).not.toContain(word.toLowerCase());
      expect(board.clues.some((c) => c.text === text)).toBe(false);
      board.clues.push(create(ClueSchema, { text }));
    }
  }
});
it("máy chỉ bầu người hợp lệ trong lượt phụ, bỏ qua người đã bị loại", () => {
  const board = create(BoardSchema, {
    phase: Phase.RUNOFF,
    round: 1,
    active: [1n, 2n, 3n],
    candidates: [1n, 3n],
    clues: [
      { round: 1, player: 3n, text: "" },
      { round: 1, player: 4n, text: "" },
    ],
  });
  expect(suspect(1n, "Mèo", board)).toBe(3n);
  expect(suspect(4n, "Chó", board)).toBeUndefined();
});
