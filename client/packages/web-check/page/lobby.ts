import { AppShell, type OpenRoom } from "@bzn/app-shell";
import { createActionId, currencyLabel, GatewayError, RoundKit, StateRoom, TableKit } from "@bzn/net";
import { browserLifecycle } from "@bzn/platform";
import { Currency, ErrorCode, RoomAvailability, type RoundView, type SeatSnapshot } from "@bzn/protocol";
import { effect, signal } from "@bzn/state";
import { type Locale, statusText, units, walletText } from "@bzn/ui-kit";
import { chatPanel } from "./chat.js";
import { tablePanel } from "./table.js";

const locale = signal<Locale>("vi");
const tr = (vi: string, en: string) => (locale.get() === "vi" ? vi : en);
const el = (id: string) => document.getElementById(id) as HTMLElement;
function node<K extends keyof HTMLElementTagNameMap>(tag: K, text = "", css = "") {
  const n = document.createElement(tag);
  n.textContent = text;
  n.className = css;
  return n;
}
const status = signal<readonly [string, string]>(["Đang kết nối…", "Connecting…"]);
function message(vi: string, en: string) {
  status.set([vi, en]);
}
effect(() => {
  el("status").textContent = tr(...status.get());
});
function problem(e: unknown) {
  if (e instanceof GatewayError && e.code === ErrorCode.RATE_LIMITED) {
    message("Chờ một giây rồi gửi lại.", "Wait one second and try again.");
  } else if (e instanceof GatewayError && e.code === ErrorCode.INSUFFICIENT_FUNDS) {
    message("Không đủ số dư khả dụng.", "Insufficient available balance.");
  } else message("Chưa hoàn tất. Kiểm tra kết nối và trạng thái phòng.", "Check your connection and room status.");
}
function button(text: string, run: () => Promise<void>, css = "", disabled = () => false) {
  const b = node("button", text, css);
  b.type = "button";
  b.onclick = async () => {
    b.disabled = true;
    try {
      await run();
    } catch (e) {
      problem(e);
    } finally {
      b.disabled = disabled();
    }
  };
  return b;
}

async function session(): Promise<{ token: string; urls: string[]; runId?: string }> {
  const player = /^\/p\/(21|22)$/.exec(location.pathname)?.[1];
  const endpoint = player ? `/demo-session/${player}` : "/demo-session";
  const r = await fetch(endpoint, { method: "POST", cache: "no-store" });
  if (!r.ok) throw new Error("Cần chạy máy chủ thử");
  return r.json();
}

async function start() {
  const demo = await session();
  let first: string | undefined = demo.token;
  // Danh mục cố định chỉ ở bài chạy thử cục bộ. Ứng dụng thật dùng loadAppConfig.
  const shell = new AppShell(
    {
      version: 1,
      expiresAtMs: Date.now() + 86_400_000,
      gatewayUrls: demo.urls,
      games: [
        { id: "manual", name: "Ván chung" },
        { id: "test-counter", name: "Bộ đếm" },
        { id: "test-instant", name: "Tức thời" },
        { id: "test-duel", name: "Đấu trí" },
      ],
    },
    {
      environment: `local-lobby-${demo.runId ?? new URL(demo.urls[0] as string).port}`,
      storage: localStorage,
      lifecycle: browserLifecycle(window, document, navigator),
      onHandlerError: problem,
      platform: "web",
      clientVersion: "demo-1",
      getToken: async () => {
        const token = first;
        first = undefined;
        return token ?? (await session()).token;
      },
    },
  );
  const roomName = (type: string) =>
    type === "table"
      ? tr("Đấu trí", "Duel")
      : type === "instant"
        ? tr("Tức thời", "Instant")
        : type === "state"
          ? tr("Bộ đếm", "Counter")
          : tr("Ván chung", "Shared round");
  const unit = (code: Currency) => currencyLabel(shell.currencies.get(), code, locale.get()).symbol;
  const label = (code: Currency) => {
    const { name, symbol, icon } = currencyLabel(shell.currencies.get(), code, locale.get());
    return (icon ? `${icon} ` : "") + name + (name === symbol ? "" : ` (${symbol})`);
  };
  const actions = new Set<bigint>();
  function panel(handle: OpenRoom) {
    const { id, client } = handle;
    if (client instanceof TableKit) return tablePanel(shell, handle, client, el("open"), tr, unit, problem);
    const view = node("article");
    view.dataset.room = String(id);
    const top = node("div", "", "row");
    const title = node("h3");
    const leave = button("", () => handle.leave(), "quiet");
    top.append(title, leave);
    const action = node("div", "", "action");
    const outcome = node("p");
    let displayed: RoundView | undefined;
    function showRound(state: RoundView) {
      if (
        displayed &&
        (BigInt(displayed.round) > BigInt(state.round) ||
          (displayed.round === state.round && !displayed.betsOpen && state.betsOpen))
      )
        return;
      displayed = state;
      outcome.textContent = `#${state.round}`;
      submit.disabled = !state.betsOpen || actions.has(id);
    }
    const submit = button(
      "",
      async () => {
        if (actions.has(id)) return;
        actions.add(id);
        leave.disabled = true;
        try {
          if (client instanceof RoundKit) {
            if (!displayed) throw new Error("Đang đọc ván");
            await client.submit(displayed, { selection: 0, amount: BigInt(10), currency: Currency.VIN });
            const symbol = unit(Currency.VIN);
            message(`Đã giữ 10 ${symbol} cho ván này.`, `10 ${symbol} held for this round.`);
          } else if (client instanceof StateRoom) {
            const snap = await client.state();
            await client.command(createActionId(shell.serverNow()), BigInt(snap.version), 1, Uint8Array.of(1));
          } else {
            const receipt = await client.submit({
              amount: BigInt(10),
              currency: Currency.VIN,
              parameters: Uint8Array.of(2),
            });
            outcome.textContent = `+${units(BigInt(receipt.payout), locale.get())} ${unit(Currency.VIN)}`;
          }
          await update();
        } finally {
          actions.delete(id);
          leave.disabled = false;
        }
      },
      "",
      () => client instanceof RoundKit && !displayed?.betsOpen,
    );
    async function update() {
      if (client instanceof StateRoom) {
        const { state } = await client.state();
        outcome.textContent = String(new DataView(state.buffer, state.byteOffset, state.byteLength).getBigInt64(0));
      } else if (client instanceof RoundKit) {
        showRound(await client.state());
      }
    }
    if (client instanceof RoundKit) {
      submit.disabled = true;
      handle.subscribe(() => client.watch(showRound));
    }
    action.append(outcome, submit);
    const seats = node("div", "", "seating");
    const clientSeats = handle.seats;
    const chairs = signal<SeatSnapshot | undefined>(undefined);
    let fetching = false;
    let changing = false;
    let stamp = 0;
    if (clientSeats) {
      handle.subscribe(() => {
        const refresh = async () => {
          if (fetching || changing || !handle.active || !shell.session.online.get()) return;
          fetching = true;
          const before = stamp;
          try {
            const next = await clientSeats.list();
            if (handle.active && stamp === before) chairs.set(next);
          } catch (e) {
            if (handle.active && stamp === before) {
              chairs.set(undefined);
              problem(e);
            }
          } finally {
            fetching = false;
          }
        };
        void refresh();
        const timer = setInterval(() => void refresh(), 4000);
        const stop = effect(() => {
          const state = chairs.get();
          if (!state || !shell.session.online.get()) {
            seats.replaceChildren();
            return;
          }
          const mine = state.occupied.find((s) => s.reservationId);
          seats.replaceChildren(
            ...Array.from({ length: state.capacity }, (_, position) => {
              const seat = state.occupied.find((s) => s.position === position);
              const label = seat?.reservationId
                ? seat.confirmed
                  ? tr("Trả ghế", "Release seat")
                  : tr("Xác nhận ghế", "Confirm seat")
                : seat
                  ? tr("Đã có người", "Occupied")
                  : tr("Giữ ghế", "Hold seat");
              const choose = button(
                `${label} ${position + 1}`,
                async () => {
                  if (changing || !handle.active) return;
                  changing = true;
                  stamp++;
                  try {
                    const next = seat
                      ? await (seat.confirmed ? clientSeats.release(seat) : clientSeats.confirm(seat))
                      : await clientSeats.reserve(position, createActionId(shell.serverNow()));
                    if (handle.active) chairs.set(next);
                  } catch (e) {
                    chairs.set(undefined);
                    throw e;
                  } finally {
                    changing = false;
                    if (!chairs.get()) void refresh();
                  }
                },
                "quiet",
              );
              choose.disabled = Boolean(seat ? !seat.reservationId : mine);
              return choose;
            }),
          );
        });
        return () => {
          clearInterval(timer);
          stop();
        };
      });
    }
    view.append(top, action, seats);
    el("open").append(view);
    const labels = effect(() => {
      title.textContent = `${roomName(client instanceof StateRoom ? "state" : client instanceof RoundKit ? "round" : "instant")} · ${id}`;
      leave.textContent = tr("Rời phòng", "Leave");
      submit.textContent =
        client instanceof StateRoom ? tr("Tăng 1", "Add 1") : tr("Chơi 10 ", "Play 10 ") + unit(Currency.VIN);
    });
    const chat = chatPanel(shell, handle.conversation, view, tr, problem);
    void update().catch(problem);
    return () => {
      labels();
      chat();
      view.remove();
    };
  }
  const active = new Map<bigint, () => void>();
  const quickIds = new Map<string, string>();
  const finding = new Set<string>();
  const history = el("history") as HTMLDetailsElement;
  const filter = history.querySelector("form") as HTMLFormElement;
  const selector = filter.querySelector("select") as HTMLSelectElement;
  const reference = filter.querySelector("input") as HTMLInputElement;
  const find = filter.querySelector("button") as HTMLButtonElement;
  const more = history.lastElementChild as HTMLButtonElement;
  const lines = history.querySelector("ol") as HTMLOListElement;
  let cursor = "";
  let request = 0;
  function resetHistory() {
    ++request;
    lines.replaceChildren();
    cursor = "";
    more.hidden = true;
    find.disabled = false;
  }
  async function ledger(next = false) {
    if (!next) resetHistory();
    const page = ++request;
    find.disabled = true;
    more.hidden = true;
    const currency = selector.value === "2" ? Currency.XU : Currency.VIN;
    try {
      const result = await shell.lobby.walletHistory(currency, reference.value.trim(), cursor);
      if (page !== request || !shell.session.online.get()) return;
      for (const item of result.entries) {
        const when = new Date(Number(item.bookedAtMs)).toLocaleString(locale.get() === "vi" ? "vi-VN" : "en-GB");
        const amount = BigInt(item.amount);
        const line = node("li");
        line.append(
          node("strong", `${(amount > BigInt(0) ? "+" : "") + units(amount, locale.get())} ${unit(currency)}`),
          node("span", when),
          node("code", item.transactionId),
        );
        lines.append(line);
      }
      if (!lines.childElementCount) lines.append(node("li", tr("Chưa có bút toán phù hợp.", "No matching entries.")));
      cursor = result.nextBeforeTxId;
      more.hidden = !cursor;
    } catch (e) {
      if (request === page) {
        lines.append(
          node(
            "li",
            tr("Chưa tra được. Kiểm tra mã giao dịch và kết nối.", "Check the transaction ID and connection."),
          ),
        );
        problem(e);
      }
    } finally {
      if (request === page) find.disabled = false;
    }
  }
  filter.onsubmit = (e) => {
    e.preventDefault();
    void ledger();
  };
  reference.oninput = resetHistory;
  selector.onchange = () => void ledger();
  more.onclick = () => void ledger(true);
  history.ontoggle = () => {
    if (history.open) void ledger();
    else resetHistory();
  };
  const cleanup = [
    effect(() => {
      for (const option of selector.options) option.textContent = label(Number(option.value));
      const header = history.querySelector("summary") as HTMLElement;
      header.textContent = tr("Lịch sử giao dịch đã ghi sổ", "Posted transactions");
      reference.placeholder = tr("Mã giao dịch hoặc mã lệnh", "Transaction or action ID");
      reference.setAttribute("aria-label", reference.placeholder);
      find.textContent = tr("Tra cứu", "Search");
      more.textContent = tr("Xem thêm", "More");
      if (!shell.session.online.get()) {
        resetHistory();
        history.open = false;
      }
    }),
    chatPanel(shell, shell.lobbyChat, el("lobby-chat"), tr, problem),
    effect(() => {
      const rooms = shell.directory.get()?.rooms;
      el("jackpots").replaceChildren(
        ...shell.jackpots.get().map((pot) => {
          const room = rooms?.find((r) => r.archetype === "instant" && r.gameId === pot.gameId);
          const name = room?.moduleId === "test-instant" ? roomName("instant") : (room?.gameName ?? String(pot.gameId));
          const stake = BigInt(pot.stake);
          const tier = stake ? ` · ${units(stake, locale.get())}` : "";
          const amount = units(BigInt(pot.amount), locale.get());
          return node("span", `${tr("Hũ ", "Jackpot ") + name + tier} · ${amount} ${unit(pot.currency)}`);
        }),
      );
    }),
    effect(() => {
      document.documentElement.lang = locale.get();
      el("lang").textContent = tr("EN", "VI");
      el("mode").textContent = tr("MÔI TRƯỜNG THỬ", "TEST ENVIRONMENT");
      el("title").textContent = tr("Sảnh trò chơi", "Game lobby");
      el("rooms-title").textContent = tr("Danh sách phòng", "Rooms");
      el("reload").textContent = tr("Làm mới", "Refresh");
      el("greeting").textContent = shell.session.online.get()
        ? tr("ĐÃ KẾT NỐI", "CONNECTED")
        : tr("ĐANG ĐỒNG BỘ", "SYNCING");
      el("player").textContent = tr("Người chơi ", "Player ") + (shell.session.userId.get() ?? "…");
      el("wallets").replaceChildren(
        ...[Currency.VIN, Currency.XU].map((currency) => {
          const value = walletText(shell.balances.balance(currency).get(), locale.get());
          const card = node("article");
          card.id = Currency[currency];
          card.append(
            node("small", `${label(currency)} · ${tr("KHẢ DỤNG", "AVAILABLE")}`),
            node("strong", value.available),
            node(
              "p",
              tr("Đang giữ  ", "Held  ") + value.held + (value.stale ? tr(" · Đang đồng bộ", " · Syncing") : ""),
            ),
          );
          return card;
        }),
      );
    }),
    effect(() => {
      const listing = shell.directory.get();
      const joined = shell.rooms.get();
      for (const [id, remove] of active) {
        if (!joined.some((r) => r.id === id)) {
          remove();
          active.delete(id);
        }
      }
      for (const handle of joined) if (!active.has(handle.id)) active.set(handle.id, panel(handle));
      el("online").textContent = listing?.onlinePlayers
        ? listing.onlinePlayers + tr(" người trực tuyến", " online")
        : tr("Đang cập nhật…", "Updating…");
      const groups = new Set<string>();
      el("quick").replaceChildren(
        ...(listing?.rooms ?? []).flatMap((room) => {
          const group = room.seatGroup;
          if (!group || ![RoomAvailability.ONLINE, RoomAvailability.LIMITED].includes(room.availability)) return [];
          const key = JSON.stringify([
            group.moduleId,
            group.rulesVersion,
            group.currency,
            String(group.stake),
            String(group.buyIn),
            String(group.fee),
          ]);
          if (groups.has(key)) return [];
          groups.add(key);
          const label =
            tr("Tìm ghế · ", "Find seat · ") +
            room.gameName +
            (group.currency
              ? ` · ${group.stake} ${unit(group.currency)}${tr(" · Vào bàn ", " · Buy-in ")}${group.buyIn}${tr(" · Phí ", " · Fee ")}${group.fee}`
              : tr(" · Miễn phí", " · Free"));
          const find = button(
            label,
            async () => {
              if (finding.has(key)) return;
              finding.add(key);
              const id = quickIds.get(key) ?? createActionId(shell.serverNow());
              quickIds.set(key, id);
              try {
                const held = await shell.lobby.quickSeat(group, id);
                if (!active.has(held.roomId)) {
                  await shell.refresh();
                  await shell.enter(held.roomId);
                }
                quickIds.delete(key);
                message("Đã giữ ghế. Kiểm tra và xác nhận trong phòng.", "Seat held. Review and confirm in the room.");
              } catch (e) {
                if (e instanceof GatewayError) {
                  quickIds.delete(key);
                  if (e.code === ErrorCode.UNAVAILABLE || e.code === ErrorCode.STALE_STATE) {
                    message(
                      "Hết ghế phù hợp hoặc bạn đã có chỗ. Kiểm tra phòng đang mở.",
                      "No available seat or already seated.",
                    );
                    return;
                  }
                }
                throw e;
              } finally {
                finding.delete(key);
              }
            },
            "quiet",
          );
          find.disabled = finding.has(key);
          return [find];
        }),
      );
      el("catalog").replaceChildren(
        ...(listing?.rooms ?? []).map((room) => {
          const row = node("div", "", "room");
          const info = node("div");
          const id = BigInt(room.roomId);
          const count = active.has(id) && !room.onlinePlayers ? "…" : room.onlinePlayers;
          const text = `${statusText(room.availability, locale.get())}  ·  ${count}${tr(" người", count === 1 ? " player" : " players")}`;
          info.append(node("h3", `${roomName(room.archetype)} · ${id}`), node("p", text));
          if (room.archetype === "manual" || room.archetype === "round") {
            info.append(
              node(
                "p",
                String(room.completedRounds) +
                  tr(" ván đã chốt · ", " completed · ") +
                  String(room.cancelledRounds) +
                  tr(" ván huỷ", " cancelled"),
              ),
            );
          }
          if (room.notice) info.append(node("p", room.notice));
          const inside = active.has(id);
          const enter = button(inside ? tr("Đã vào", "Joined") : tr("Vào phòng", "Join"), async () => {
            await shell.enter(id);
            await shell.refresh();
          });
          enter.disabled = inside || ![RoomAvailability.ONLINE, RoomAvailability.LIMITED].includes(room.availability);
          row.append(info, enter);
          return row;
        }),
      );
    }),
  ];
  el("lang").onclick = () => locale.set(locale.get() === "vi" ? "en" : "vi");
  el("reload").onclick = () => void shell.reconcile().catch(problem);
  const updateClock = () => {
    el("time").textContent = new Date(shell.serverNow()).toLocaleTimeString(locale.get() === "vi" ? "vi-VN" : "en-GB");
  };
  updateClock();
  const clock = setInterval(updateClock, 1000);
  window.addEventListener(
    "pagehide",
    () => {
      clearInterval(clock);
      for (const off of cleanup) off();
      for (const off of active.values()) off();
      shell.close();
    },
    { once: true },
  );
  await shell.start();
  message("Tiền thử được đặt lại khi dừng máy chủ mẫu.", "Demo funds reset when the server stops.");
}
void start().catch(problem);
