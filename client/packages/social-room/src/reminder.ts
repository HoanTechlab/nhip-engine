export function reminders(namespace: string) {
  const settings = document.getElementById("turn-settings") as HTMLButtonElement;
  const dialog = document.getElementById("reminders") as HTMLDialogElement;
  const enabled = document.getElementById("turn-buzz") as HTMLInputElement;
  const preview = document.getElementById("buzz-preview") as HTMLElement;
  const info = document.getElementById("buzz-info") as HTMLElement;
  const preference = `${namespace}-turn-buzz`;
  const previous = `${namespace}-buzz-turn`;
  let personalReminder: ((turn: string, cue: HTMLElement) => void) | undefined;
  function useTurnReminder(reminder: (turn: string, cue: HTMLElement) => void) {
    personalReminder = reminder;
    updateSettings();
  }

  function updateSettings() {
    settings.classList.toggle("enabled", enabled.checked);
    settings.title = enabled.checked ? "Nhắc lượt đang bật" : "Nhắc lượt đang tắt";
    info.textContent = `${
      typeof navigator.vibrate === "function"
        ? "Thông báo sẽ sáng lên và rung hai nhịp nếu thiết bị cho phép."
        : "Trình duyệt này chỉ hỗ trợ nhắc trên màn hình."
    } Lựa chọn được lưu trong thẻ này.${personalReminder ? " Âm thanh, rung và chế độ không làm phiền theo cài đặt thông báo." : ""}`;
  }

  enabled.checked = sessionStorage.getItem(preference) === "on";
  updateSettings();
  settings.onclick = () => {
    preview.replaceChildren();
    dialog.showModal();
  };
  enabled.onchange = () => {
    sessionStorage.setItem(preference, enabled.checked ? "on" : "off");
    updateSettings();
  };

  function buzz(target: HTMLElement) {
    target.classList.add("buzz");
    try {
      navigator.vibrate?.([80, 65, 100]);
    } catch {
      // Trình duyệt có thể chặn rung. Thông báo trên màn hình vẫn hoạt động.
    }
  }

  (document.getElementById("try-buzz") as HTMLButtonElement).onclick = () => {
    const sample = document.createElement("strong");
    sample.textContent = "Đến lượt bạn";
    preview.replaceChildren(sample);
    buzz(sample);
  };

  // Chỉ lưu dấu lượt của chính người chơi trong thẻ hiện tại, kể cả khi họ bật nhắc giữa lượt.
  function remindMe(turn: string, cue: HTMLElement) {
    if (sessionStorage.getItem(previous) === turn) return;
    sessionStorage.setItem(previous, turn);
    if (!enabled.checked) return;
    if (personalReminder) personalReminder(turn, cue);
    else buzz(cue);
  }

  return { useTurnReminder, remindMe };
}
