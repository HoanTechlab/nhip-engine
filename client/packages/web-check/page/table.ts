import type { AppShell, OpenRoom } from "@bzn/app-shell";
import { createActionId, type TableKit } from "@bzn/net";
import { type Currency, type SeatSnapshot, TablePhase, type TableView } from "@bzn/protocol";
import { effect, signal } from "@bzn/state";

import { chatPanel } from "./chat.js";

type Translate = (vi: string, en: string) => string;

export function tablePanel(
  shell: AppShell,
  handle: OpenRoom,
  client: TableKit,
  parent: HTMLElement,
  tr: Translate,
  currencyUnit: (code: Currency) => string,
  problem: (e: unknown) => void,
) {
  const card = document.createElement("article");
  card.className = "duel";
  const title = document.createElement("h3");
  const terms = document.createElement("p");
  const status = document.createElement("p");
  status.className = "phase";
  status.setAttribute("aria-live", "polite");
  const controls = document.createElement("div");
  controls.className = "seating";
  const result = document.createElement("strong");
  const duration = document.createElement("time");
  card.append(title, terms, status, duration, result, controls);
  parent.append(card);
  const stopChat = chatPanel(shell, handle.conversation, card, tr, problem);
  const current = signal<{ view: TableView; seats: SeatSnapshot } | undefined>(undefined);
  let disposed = false;
  let writing = false;
  let reading = false;
  let version = 0;
  let last = "";
  const key = () => createActionId(shell.serverNow());
  async function refresh() {
    if (disposed || writing || reading || !handle.active || !shell.session.online.get()) return;
    reading = true;
    const n = version;
    try {
      const [view, seats] = await Promise.all([client.view(), client.seats.list()]);
      if (disposed || !handle.active || n !== version) return;
      const digest = JSON.stringify([view, seats], (_k, v) => (typeof v === "bigint" ? v.toString() : v));
      if (digest !== last) {
        last = digest;
        current.set({ view, seats });
      }
    } catch (e) {
      if (!disposed && n === version) {
        current.set(undefined);
        last = "";
        problem(e);
      }
    } finally {
      reading = false;
    }
  }
  function control(text: string, run: () => Promise<unknown>, muted = false) {
    const b = document.createElement("button");
    b.type = "button";
    b.textContent = text;
    if (muted) b.className = "quiet";
    b.onclick = async () => {
      if (writing || disposed || !handle.active) return;
      writing = true;
      version++;
      for (const button of controls.querySelectorAll("button")) button.disabled = true;
      try {
        await run();
      } catch (e) {
        problem(e);
      } finally {
        writing = false;
        last = "";
        current.set(undefined);
        await refresh();
      }
    };
    controls.append(b);
  }
  const stop = effect(() => {
    title.textContent = `${tr("Đấu trí", "Duel")} · ${handle.id}`;
    controls.replaceChildren();
    const state = current.get();
    duration.textContent = "";
    result.textContent = "";
    if (!shell.session.online.get() || !state) {
      status.textContent = tr("Đang đồng bộ…", "Syncing…");
      terms.textContent = "";
      return;
    }
    const { view, seats } = state;
    const unit = ` ${currencyUnit(view.currency)}`;
    terms.textContent =
      tr("Ký quỹ ", "Buy-in ") +
      view.buyIn +
      unit +
      tr(" · Mức ", " · Stake ") +
      view.stake +
      tr(" · Phí khi thắng ", " · Winner fee ") +
      view.fee +
      tr(". Hoà hoặc hết giờ khi thiếu lựa chọn sẽ hoàn đủ.", ". A tie or missing choice refunds both players.");
    const mine = seats.occupied.find((s) => s.reservationId);
    switch (view.phase) {
      case TablePhase.FUNDING:
      case TablePhase.READY:
        status.textContent = view.leaving
          ? tr("Đang rời bàn", "Leaving table")
          : view.phase === TablePhase.FUNDING
            ? tr("Đang chuyển ký quỹ…", "Moving funds…")
            : tr("Đang chờ người thứ hai…", "Waiting for another player…");
        if (!view.leaving)
          control(tr("Yêu cầu rời", "Request exit"), () => client.requestExit(key(), view.reservationId), true);
        break;
      case TablePhase.PLAYING:
        status.textContent = tr(
          "Đá thắng kéo, kéo thắng giấy, giấy thắng đá.",
          "Rock beats scissors, scissors beat paper, paper beats rock.",
        );
        for (const [i, label] of [tr("Đá", "Rock"), tr("Giấy", "Paper"), tr("Kéo", "Scissors")].entries()) {
          if (view.myChoice === i + 1) result.textContent = tr("Bạn chọn ", "Your choice · ") + label;
          if (!view.myChoice) control(label, () => client.pick(key(), view, i + 1));
        }
        break;
      case TablePhase.RETURNING:
        status.textContent = tr("Đang chuyển về ví…", "Returning funds…");
        break;
      default:
        if (view.phase === TablePhase.CLOSED)
          result.textContent = tr("Đã hoàn về ví ", "Returned to wallet ") + view.returned + unit;
        if (view.phase === TablePhase.DECLINED) result.textContent = tr("Không đủ số dư", "Insufficient funds");
        if (mine && !mine.confirmed) {
          status.textContent = tr("Đang giữ ghế ", "Holding seat ") + (mine.position + 1);
          control(tr("Xác nhận ", "Confirm ") + view.buyIn + unit, () => client.buyIn(key(), mine.reservationId, view));
          control(tr("Trả ghế", "Release seat"), () => client.seats.release(mine), true);
        } else {
          status.textContent = `${tr("Đang xem · ", "Watching · ") + seats.occupied.length}/${seats.capacity}`;
          for (let pos = 0; pos < seats.capacity; pos++) {
            if (!seats.occupied.some((s) => s.position === pos))
              control(tr("Chọn ghế ", "Choose seat ") + (pos + 1), () => client.seats.reserve(pos, key()));
          }
        }
    }
    control(tr("Đóng màn hình", "Close view"), () => handle.leave(), true);
  });
  function clock() {
    const state = current.get();
    if (!state || !shell.session.online.get()) return;
    const until =
      state.view.phase === TablePhase.PLAYING
        ? state.view.expiresAtMs
        : state.seats.occupied.find((s) => s.reservationId && !s.confirmed)?.expiresAtMs;
    duration.textContent = until ? `${Math.max(0, Math.ceil((Number(until) - shell.serverNow()) / 1000))} s` : "";
  }
  void refresh();
  const poll = setInterval(() => {
    clock();
    void refresh();
  }, 500);
  return () => {
    disposed = true;
    clearInterval(poll);
    stop();
    stopChat();
    card.remove();
  };
}
