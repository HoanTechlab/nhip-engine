import { Connection, HostedRoom } from "@bzn/net";
import { ErrorCode, type RoomInvitation } from "@bzn/protocol";
import type { Harness } from "../../net/test-integration/support/harness.js";
import { type Board, boardOf, choices, freeSeat, handOf, move, Phase } from "../src/game.js";

// Chỉ chạy trong tiến trình thử trên máy chủ. Không đóng gói từ điển hay thông tin đăng nhập máy vào trang web.
export const hints: Record<string, string[]> = {
  "Cà phê": [
    "Mùi thơm buổi sáng",
    "Để lâu thì đá tan",
    "Đôi lúc hơi đắng",
    "Uống xong tỉnh hẳn",
    "Mình hay pha cùng sữa",
    "Có loại nhỏ từng giọt",
  ],
  "Trà sữa": [
    "Thường gọi thêm topping",
    "Để lâu thì đá tan",
    "Có thể chọn ít đường",
    "Hay mang đi trong cốc lớn",
    "Hút bằng ống to",
    "Có những viên tròn dai",
  ],
  "Bánh mì": [
    "Mua nhanh trước giờ học",
    "Kẹp nhân mặn",
    "Vỏ ngoài giòn",
    "Hay có rau thơm",
    "Cầm ăn khi di chuyển",
    "Dáng khá dài",
  ],
  Hamburger: [
    "Kẹp nhân mặn",
    "Hay bán kèm khoai chiên",
    "Có thể cho thêm phô mai",
    "Dùng tay để ăn",
    "Hai nửa tròn",
    "Hạt mè ở phía trên",
  ],
  Phở: ["Khói bốc nghi ngút", "Nước dùng rất thơm", "Ăn kèm rau", "Sợi trắng dẹt", "Hay gọi tái", "Có mùi quế hồi"],
  "Bún bò": ["Khói bốc nghi ngút", "Nước dùng rất thơm", "Ăn kèm rau", "Sợi tròn to", "Có chút cay", "Mùi sả khá rõ"],
  "Xe đạp": [
    "Có hai bánh",
    "Dùng để đi học",
    "Không cần đổ xăng",
    "Lên dốc khá mệt",
    "Có thể gắn giỏ",
    "Chân hoạt động liên tục",
  ],
  "Xe máy": [
    "Có hai bánh",
    "Dùng để đi học",
    "Hay thấy giờ tan tầm",
    "Phải đội mũ bảo hiểm",
    "Vặn tay để tăng tốc",
    "Có tiếng động cơ",
  ],
  "Sân bay": [
    "Phải có vé",
    "Nhiều người kéo vali",
    "Có khu chờ",
    "Hay kiểm tra hành lý",
    "Nghe thông báo đổi cửa",
    "Mình thường tới trước hai tiếng",
  ],
  "Nhà ga": [
    "Phải có vé",
    "Nhiều người kéo vali",
    "Có khu chờ",
    "Tiếng còi từ xa",
    "Có người đứng đợi trên ke",
    "Nhìn thấy đường ray",
  ],
  Mưa: [
    "Từ trên trời rơi xuống",
    "Cửa kính bị mờ",
    "Thường phải che ô",
    "Nghe tiếng trên mái tôn",
    "Dễ bị ướt áo",
    "Có khi kèm sấm",
  ],
  Tuyết: [
    "Từ trên trời rơi xuống",
    "Cửa kính bị mờ",
    "Rất lạnh",
    "Có thể nặn hình",
    "Phủ trắng cả phố",
    "Chạm vào sẽ tan",
  ],
  "Mặt trăng": [
    "Nhìn lên trời sẽ thấy",
    "Tròn và sáng",
    "Xuất hiện trong thơ",
    "Có lúc chỉ còn một phần",
    "Thường thấy khi trời tối",
    "Gợi nhớ trung thu",
  ],
  "Mặt trời": [
    "Nhìn lên trời sẽ thấy",
    "Tròn và sáng",
    "Xuất hiện trong thơ",
    "Thức dậy ở phía đông",
    "Không nên nhìn thẳng",
    "Cho cảm giác ấm áp",
  ],
  Biển: ["Đi nghỉ hè rất thích", "Cần đồ bơi", "Thấy màu xanh", "Có vị mặn", "Có cát dưới chân", "Nghe tiếng sóng"],
  "Hồ bơi": [
    "Đi nghỉ hè rất thích",
    "Cần đồ bơi",
    "Thấy màu xanh",
    "Thường có chia làn",
    "Mùi chất khử trùng",
    "Có ghi độ sâu",
  ],
  "Bút chì": [
    "Đồ dùng học tập",
    "Cầm bằng ba ngón tay",
    "Dễ sửa khi viết sai",
    "Cần gọt",
    "Nét màu xám",
    "Dùng để phác thảo",
  ],
  "Bút bi": [
    "Đồ dùng học tập",
    "Cầm bằng ba ngón tay",
    "Không nên làm rơi",
    "Có ruột mực",
    "Một số loại bấm được",
    "Thường dùng để ký",
  ],
  Mèo: ["Nuôi trong nhà", "Có bốn chân", "Rất thích ngủ", "Hay leo trèo", "Tự liếm lông", "Thích chui vào hộp giấy"],
  Chó: ["Nuôi trong nhà", "Có bốn chân", "Thích ra ngoài chơi", "Hay vẫy đuôi", "Rất thính mũi", "Giữ nhà giỏi"],
  "Dưa hấu": [
    "Ăn lạnh ngon hơn",
    "Có nhiều hạt",
    "Trái cây mùa hè",
    "Vỏ màu xanh",
    "Bổ ra thành từng miếng lớn",
    "Thường có ruột đỏ",
  ],
  "Thanh long": [
    "Ăn lạnh ngon hơn",
    "Có nhiều hạt",
    "Trái cây mùa hè",
    "Vỏ có nhiều tai",
    "Có loại ruột trắng",
    "Màu hồng nổi bật",
  ],
  Nến: [
    "Lúc mất điện rất hữu ích",
    "Phát sáng trong đêm",
    "Nhỏ gọn",
    "Dùng trong sinh nhật",
    "Có thể có mùi thơm",
    "Gió mạnh dễ tắt",
  ],
  "Đèn pin": [
    "Lúc mất điện rất hữu ích",
    "Phát sáng trong đêm",
    "Nhỏ gọn",
    "Mang theo khi cắm trại",
    "Chiếu được khá xa",
    "Có nút bật tắt",
  ],
  "Thư viện": [
    "Có nhiều kệ",
    "Người mê đọc rất thích",
    "Có thể ngồi rất lâu",
    "Phải giữ yên tĩnh",
    "Có thẻ thành viên",
    "Nhớ trả đúng hạn",
  ],
  "Nhà sách": [
    "Có nhiều kệ",
    "Người mê đọc rất thích",
    "Thường có đồ dùng học tập",
    "Có quầy thanh toán",
    "Hay có giảm giá",
    "Có thể mua quà",
  ],
  "Tủ lạnh": [
    "Trong nhà",
    "Cần dùng điện",
    "Trời nóng càng cần",
    "Thường đặt ở bếp",
    "Mở ra có đèn",
    "Giúp bảo quản thức ăn",
  ],
  "Máy lạnh": [
    "Trong nhà",
    "Cần dùng điện",
    "Trời nóng càng cần",
    "Thường treo sát trần",
    "Dùng điều khiển từ xa",
    "Có thể hẹn giờ ngủ",
  ],
  Guitar: [
    "Có thể chơi nhạc",
    "Dùng cả hai tay",
    "Có thể đệm hát",
    "Hay gặp khi đi cắm trại",
    "Ôm vào lòng",
    "Dùng ngón tay gảy",
  ],
  Piano: [
    "Có thể chơi nhạc",
    "Dùng cả hai tay",
    "Có thể đệm hát",
    "Có màu đen trắng",
    "Rất khó di chuyển",
    "Có bàn đạp dưới chân",
  ],
  "Bóng đá": [
    "Chơi theo đội",
    "Cần sân rộng",
    "Có trọng tài",
    "Chủ yếu dùng chân",
    "Có thủ môn",
    "Thường thấy trên sân cỏ",
  ],
  "Bóng rổ": [
    "Chơi theo đội",
    "Cần sân rộng",
    "Có trọng tài",
    "Chiều cao là lợi thế",
    "Có động tác bật nhảy",
    "Ném vào vòng tròn",
  ],
  "Đồng hồ": [
    "Dùng để xem thời gian",
    "Có nhiều con số",
    "Có loại treo tường",
    "Có thể đeo tay",
    "Đôi khi nghe tiếng tích tắc",
    "Giúp đặt báo thức",
  ],
  Lịch: [
    "Dùng để xem thời gian",
    "Có nhiều con số",
    "Có loại treo tường",
    "Hay thay vào đầu năm",
    "Có ngày màu đỏ",
    "Giúp lên kế hoạch",
  ],
  "Kính râm": [
    "Đi nắng hay dùng",
    "Phụ kiện đi chơi",
    "Thường mang ra bãi biển",
    "Có hai bên",
    "Giúp đỡ chói",
    "Nằm trên sống mũi",
  ],
  "Mũ rộng vành": [
    "Đi nắng hay dùng",
    "Phụ kiện đi chơi",
    "Thường mang ra bãi biển",
    "Có thể đan bằng cói",
    "Đội trên đầu",
    "Che cả gáy",
  ],
};
const sample = <T>(items: T[]) => items[Math.floor(Math.random() * items.length)];
export function suggest(word: string, board: Board) {
  const key = (s: string) =>
    s
      .toLowerCase()
      .normalize("NFD")
      .replaceAll("đ", "d")
      .replace(/[^\p{L}\p{N}]/gu, "");
  const used = new Set(board.clues.map((c) => key(c.text)));
  const options = hints[word] ?? [];
  return (
    sample(options.filter((text) => !used.has(key(text)))) ??
    sample(options.map((text) => `Mình nghĩ là ${text.toLowerCase()}`).filter((text) => !used.has(key(text))))
  );
}

// Không đọc vai hoặc từ người khác. Ưu tiên người bỏ lượt, rồi xét các mô tả công khai khác chủ đề.
export function suspect(me: bigint, word: string, board: Board) {
  const candidates = choices(board, me);
  const latest = board.clues.filter((c) => c.round === board.round && candidates.includes(c.player));
  const silent = latest.filter((c) => !c.text);
  if (silent.length) return sample(silent)?.player;
  // So mức trùng từ thay vì so cả câu với kịch bản. Người thật có thể dùng cách diễn đạt khác.
  const words = (s: string) => s.toLowerCase().match(/\p{L}{3,}/gu) ?? [];
  const topic = new Set(words(hints[word]?.join(" ") ?? ""));
  const odd = latest.filter((c) => !words(c.text).some((token) => topic.has(token)));
  return sample(Math.random() < 0.35 && odd.length ? odd.map((c) => c.player) : candidates);
}

export const BOT_BASE = 10000;
const botNames = ["Mây", "Cáo", "Mực", "Nâu", "Nắng", "Bơ", "Sóc", "Mít"];
type Ticket = Pick<RoomInvitation, "roomId" | "key" | "invitationId">;

/** Mỗi máy có một tài khoản riêng, vào bằng lời mời một lần của chủ phòng. */
export class TrialBots {
  private next = BOT_BASE;
  private readonly live = new Map<number, Connection>();
  constructor(private readonly harness: Harness) {}
  stop() {
    for (const conn of this.live.values()) conn.stop();
    this.live.clear();
  }

  async add(ticket: Ticket) {
    if (this.live.size >= 128) throw new Error("Hết chỗ thử");
    const id = this.next++;
    const me = BigInt(id);
    const conn = new Connection({
      autoSyncBalances: false,
      urls: [this.harness.url(id % 2 ? "A" : "B")],
      getToken: () => this.harness.token(id),
      clientVersion: "spy-bot",
      platform: "node",
      environment: "spy-bot",
    });
    const room = new HostedRoom(conn, ticket.roomId);
    this.live.set(id, conn);
    let timer: ReturnType<typeof setTimeout> | undefined;
    let aloneSince = 0;
    let stopped = false;
    const remove = async () => {
      if (stopped) return;
      stopped = true;
      clearTimeout(timer);
      this.live.delete(id);
      await room.leave().catch(() => {});
      conn.stop();
    };
    conn.on("roomRemoved", () => void remove());
    const act = async () => {
      const view = await room.view();
      const member = view.members.find((m) => m.userId === me);
      if (!member) return remove();
      const humans = view.members.filter((m) => m.userId < BigInt(BOT_BASE));
      if (!humans.length) {
        aloneSince ||= Date.now();
        if (Date.now() - aloneSince > 10000) return remove();
        return;
      }
      aloneSince = 0;
      const human = humans.find((m) => m.seated) ?? humans[0];
      if (view.host === me && human) await room.transfer(human.userId);
      const match = view.current;
      if (!match) {
        if (member.seated && !member.ready) await room.ready();
        return;
      }
      if (view.vote && !view.vote.approvals.includes(me)) {
        await room.vote(match.match, view.vote.voteId, true);
        return;
      }
      const hand = handOf(view);
      if (!hand || hand.votedFor) return;
      const board = boardOf(match);
      if (board.phase === Phase.CLUE && match.turnPlayer === me) {
        const clue = suggest(hand.word, board);
        await move(room, conn, match, clue ? { clue } : { pass: true });
      } else if (board.phase === Phase.DISCUSSION && board.active.includes(me) && !board.readyToVote.includes(me)) {
        await move(room, conn, match, { readyToVote: true });
      } else if (board.phase === Phase.VOTE || board.phase === Phase.RUNOFF) {
        const vote = suspect(me, hand.word, board);
        if (vote) await move(room, conn, match, { vote });
      }
    };
    const loop = async () => {
      if (stopped || !this.live.has(id)) return;
      try {
        await act();
      } catch (err) {
        if (err instanceof Error && "code" in err && err.code === ErrorCode.PERMISSION_DENIED) return remove();
      }
      if (!stopped) timer = setTimeout(loop, 1000 + Math.random() * 900);
    };
    try {
      conn.start();
      await conn.whenReady();
      const joined = await room.accept(ticket, botNames[(id - BOT_BASE) % botNames.length] ?? "Máy");
      const free = freeSeat(joined);
      if (free === undefined || joined.current) throw new Error("Phòng không còn ghế trống");
      await room.takeSeat(free);
      await room.ready();
      timer = setTimeout(loop, 1200);
    } catch (error) {
      await remove();
      throw error;
    }
  }
}
