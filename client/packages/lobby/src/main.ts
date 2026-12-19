import {
  type AccountStatus,
  IdentityError,
  type LoginProvider,
  onAccountChange,
  type PlayerAccount,
  WebIdentity,
} from "@bzn/net";
import { presence } from "./presence.js";

const el = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const identity = new WebIdentity();
const profile = el<HTMLButtonElement>("profile"),
  panel = el("panel"),
  notice = el("notice");
const dialog = el<HTMLDialogElement>("auth"),
  form = el<HTMLFormElement>("form");
const username = el<HTMLInputElement>("username"),
  nickname = el<HTMLInputElement>("nickname");
const password = el<HTMLInputElement>("password"),
  confirm = el<HTMLInputElement>("confirm");
const submit = el<HTMLButtonElement>("submit"),
  change = el<HTMLButtonElement>("switch");
const logout = el<HTMLButtonElement>("logout"),
  close = el<HTMLButtonElement>("close");
const error = el("error"),
  reveal = el("reveal");
let signup = false,
  pending = false,
  revision = 0;
let current: PlayerAccount | undefined;
let disconnect: (() => void) | undefined;

function menu(open: boolean) {
  panel.hidden = !open;
  profile.setAttribute("aria-expanded", String(open));
  if (open) el("manage").focus();
}

function paint(account?: PlayerAccount) {
  if (location.protocol === "https:" && (!disconnect || current?.userId !== account?.userId)) {
    disconnect?.();
    disconnect = presence(account?.userId, () => {
      disconnect = undefined;
      void restore();
    });
  }
  current = account;
  notice.textContent = "";
  menu(false);
  el("actions").hidden = !!account;
  el("welcome").hidden = !!account;
  profile.hidden = !account;
  el("display").textContent = account?.nickname ?? "";
  el("avatar").textContent = Array.from(account?.nickname ?? "")[0]?.toUpperCase() ?? "";
  el("handle").textContent = account ? `@${account.username}` : "";
}

async function restore() {
  if (pending) return;
  const request = ++revision;
  try {
    const account = await identity.sessionProfile();
    if (request !== revision) return;
    if (account?.userId !== current?.userId) {
      dialog.close();
      settings.close();
      closeTask();
    }
    paint(account);
  } catch {
    if (request === revision) notice.textContent = "Chưa thể kiểm tra phiên đăng nhập. Hãy thử tải lại trang.";
  }
}

function showPassword(visible: boolean) {
  password.type = visible ? "text" : "password";
  reveal.setAttribute("aria-label", visible ? "Ẩn mật khẩu" : "Hiện mật khẩu");
  reveal.setAttribute("aria-pressed", String(visible));
}

function resetErrors() {
  error.textContent = "";
  for (const input of [username, nickname, password, confirm]) input.removeAttribute("aria-invalid");
}

function showForm(register: boolean) {
  if (pending) return;
  signup = register;
  el("forgot").hidden = register;
  loadProviders();
  showPassword(false);
  resetErrors();
  password.value = confirm.value = "";
  for (const field of ["alias", "repeat", "user-hint", "pass-hint"]) el(field).hidden = !register;
  nickname.disabled = confirm.disabled = !register;
  password.autocomplete = register ? "new-password" : "current-password";
  el("title").textContent = register ? "Tạo tài khoản" : "Đăng nhập";
  el("intro").textContent = register
    ? "Một tài khoản cho tất cả trò chơi trên Mật Hội."
    : "Dùng tài khoản Mật Hội của bạn.";
  submit.textContent = register ? "Đăng ký" : "Đăng nhập";
  el("question").textContent = register ? "Đã có tài khoản?" : "Chưa có tài khoản?";
  change.textContent = register ? "Đăng nhập" : "Đăng ký";
  if (!dialog.open) dialog.showModal();
  if (window.matchMedia("(pointer: coarse)").matches) close.focus();
  else username.focus();
}

function invalid(field: HTMLInputElement, message: string) {
  error.textContent = message;
  field.setAttribute("aria-invalid", "true");
  field.focus();
}
function lock(busy: boolean) {
  pending = busy;
  ++revision;
  submit.disabled = close.disabled = change.disabled = logout.disabled = busy;
  for (const input of [username, nickname, password, confirm]) input.readOnly = busy;
  submit.textContent = busy ? "Đang xử lý…" : signup ? "Đăng ký" : "Đăng nhập";
}

function errorMessage(reason: unknown): string {
  if (reason instanceof IdentityError) {
    const messages: Record<string, string> = {
      INVALID_RECOVERY: "Tên đăng nhập hoặc mã khôi phục chưa đúng. Mã chỉ dùng được một lần.",
      OAUTH_EXPIRED: "Yêu cầu đã hết hạn hoặc đang mở ở thẻ khác. Hãy bắt đầu lại.",
      PROVIDER_DISABLED: "Cách đăng nhập này chưa được bật.",
      ACCOUNT_CHANGED: "Tài khoản đã thay đổi. Vui lòng mở lại hồ sơ.",
      ALREADY_SIGNED_IN: "Đã có phiên đăng nhập. Hãy mở hồ sơ để liên kết hoặc đăng xuất trước.",
      PASSWORD_REQUIRED: "Bạn cần đặt mật khẩu trước khi thực hiện thao tác này.",
      LINK_CONFLICT: "Liên kết đã thuộc tài khoản khác. Không có dữ liệu nào được chuyển.",
      RECENT_LOGIN_REQUIRED: "Hãy đăng nhập lại bằng tài khoản đã liên kết, sau đó đặt mật khẩu trong 5 phút.",
      INVALID_REFRESH: "Phiên đã kết thúc. Vui lòng đăng nhập lại.",
    };
    if (messages[reason.code]) return messages[reason.code] as string;

    if (reason.status === 429 || reason.code === "LOGIN_THROTTLED")
      return "Bạn đã thử nhiều lần. Vui lòng đợi một phút rồi thử lại.";
    if (reason.code === "ACCOUNT_EXISTS") return "Tên đăng nhập đã có người dùng. Hãy chọn tên khác hoặc đăng nhập.";
    if (reason.code === "INVALID_CREDENTIALS") return "Tên đăng nhập hoặc mật khẩu chưa đúng.";
    if (reason.code === "INVALID_INPUT") return "Kiểm tra lại tên đăng nhập, biệt danh và mật khẩu.";
  }
  return "Không thể kết nối. Vui lòng thử lại sau.";
}

form.oninput = resetErrors;
form.onsubmit = async (event) => {
  event.preventDefault();
  if (pending) return;
  resetErrors();
  const name = username.value.trim(),
    display = nickname.value.normalize("NFKC").trim();
  if (!/^[a-z0-9][a-z0-9._-]{2,15}$/i.test(name))
    return invalid(username, "Dùng 3–16 ký tự không dấu, bắt đầu bằng chữ cái hoặc số.");
  if (signup && (display.length > 16 || /[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/u.test(display)))
    return invalid(nickname, "Dùng biệt danh tối đa 16 ký tự, không chứa ký tự ẩn.");
  if (!password.value.trim() || password.value.length < 12)
    return invalid(password, "Mật khẩu cần ít nhất 12 ký tự và không được chỉ gồm khoảng trắng.");
  if (signup && password.value !== confirm.value) return invalid(confirm, "Hai mật khẩu chưa khớp.");
  lock(true);
  try {
    const account = await identity.signInWithPassword(signup ? "register" : "login", name, password.value, display);
    paint(account);
    dialog.close();
    profile.focus();
  } catch (reason) {
    error.textContent = errorMessage(reason);
  } finally {
    lock(false);
  }
};

profile.onclick = () => menu(Boolean(panel.hidden));
document.addEventListener("click", (event) => {
  if (event.target instanceof Element && !event.target.closest(".account")) menu(false);
});
document.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && !panel.hidden) {
    menu(false);
    profile.focus();
  }
});
logout.onclick = async () => {
  lock(true);
  try {
    await identity.logout();
    paint();
    el("login").focus();
  } catch (reason) {
    menu(false);
    notice.textContent = `Chưa đăng xuất. ${errorMessage(reason)}`;
  } finally {
    lock(false);
  }
};
el("login").onclick = () => showForm(false);
el("register").onclick = () => showForm(true);
change.onclick = () => showForm(!signup);
reveal.onclick = () => showPassword(password.type === "password");
close.onclick = () => dialog.close();
dialog.oncancel = (event) => {
  if (pending) event.preventDefault();
};
dialog.onclose = () => {
  form.reset();
  showPassword(false);
  resetErrors();
};
onAccountChange(restore);

document.addEventListener("visibilitychange", () => {
  if (!document.hidden) void restore();
});

const settings = el<HTMLDialogElement>("settings"),
  task = el<HTMLDialogElement>("task");
const taskForm = el<HTMLFormElement>("task-form"),
  taskError = el("task-error"),
  taskHelp = el("task-help");
const button = (id: string) => el<HTMLButtonElement>(id);
const titleFor = { google: "Google", facebook: "Facebook" };
const providers: LoginProvider[] = ["google", "facebook"];
let enabled: LoginProvider[] = [];
let status: AccountStatus | undefined,
  provider: LoginProvider = "google";
type Task = "create" | "reset" | "nickname" | "password" | "recovery" | "code" | "link" | "unlink" | "others";
type Field = "user" | "name" | "code" | "current" | "new" | "repeat";
const fields: Field[] = ["user", "name", "code", "current", "new", "repeat"];
const field = (key: Field) => el<HTMLInputElement>(`task-${key}`);
let mode: Task | undefined;
function offerProviders() {
  for (const name of providers) {
    button(name).disabled = pending || !enabled.includes(name);
    button(name).title = enabled.includes(name) ? `Tiếp tục với ${titleFor[name]}` : "Chưa được bật";
  }
}
async function loadProviders() {
  try {
    enabled = await identity.providers();
    const disabled = providers.filter((name) => !enabled.includes(name));
    el("availability").textContent = disabled.length
      ? `${disabled.map((n) => titleFor[n]).join(" và ")} chưa được bật.`
      : "";
  } catch {
    enabled = [];
    el("availability").textContent = "Không thể kiểm tra kết nối với nhà cung cấp.";
  }
  offerProviders();
}
async function authorize(name: LoginProvider) {
  if (pending || !enabled.includes(name)) return;
  lock(true);
  offerProviders();
  error.textContent = "";
  try {
    const url = await identity.startOAuth(name);
    password.value = confirm.value = "";
    location.assign(url);
  } catch (e) {
    error.textContent = errorMessage(e);
    lock(false);
    offerProviders();
  }
}
for (const name of providers) button(name).onclick = () => authorize(name);

function setting(id: string, text: string, action?: () => void) {
  const item = button(id);
  const value = item.querySelector("b");
  if (value) value.textContent = text;
  item.disabled = !action;
  item.onclick = action ?? null;
}

let settingsRevision = 0;
async function showSettings(message = "") {
  if (!current) return;
  const request = ++settingsRevision;
  menu(false);
  el("identity-label").textContent = `@${current.username} · ID ${current.userId}`;
  el("settings-content").hidden = true;
  el("settings-status").textContent = "Đang tải hồ sơ…";
  if (!settings.open) settings.showModal();
  try {
    const [info] = await Promise.all([identity.accountStatus(), loadProviders()]);
    if (request !== settingsRevision || !current || !settings.open) return;
    status = info;
    const has = info.hasPassword;
    setting("rename", current.nickname, () => openTask("nickname"));
    setting(
      "password-action",
      has ? "Đổi mật khẩu" : info.canSetPassword ? "Đặt mật khẩu" : "Cần đăng nhập lại",
      has || info.canSetPassword ? () => openTask("password") : undefined,
    );
    for (const name of providers) {
      const linked = info.linked.includes(name);
      const available = enabled.includes(name);
      setting(
        `${name}-action`,
        linked ? (has ? "Đã liên kết · Gỡ" : "Đã liên kết") : available ? "Liên kết" : "Chưa bật",
        has && (linked || available)
          ? () => {
              provider = name;
              openTask(linked ? "unlink" : "link");
            }
          : undefined,
      );
    }
    el("link-help").textContent = has
      ? "Liên kết thêm cách đăng nhập để dùng chung hồ sơ, ví và lịch sử chơi."
      : info.canSetPassword
        ? "Bạn có thể tiếp tục dùng tài khoản liên kết. Đặt mật khẩu nếu muốn tạo mã khôi phục hoặc thay đổi liên kết."
        : "Để đặt mật khẩu, hãy đăng xuất rồi đăng nhập lại bằng tài khoản đã liên kết. Thực hiện trong 5 phút.";
    setting(
      "recovery-action",
      info.hasRecovery ? "Tạo mã thay thế" : "Tạo mã",
      has ? () => openTask("recovery") : undefined,
    );
    setting(
      "others",
      info.sessions > 1 ? `${info.sessions - 1} phiên` : "Chỉ phiên này",
      info.sessions > 1 ? () => openTask("others") : undefined,
    );
    el("settings-content").hidden = false;
    el("settings-status").textContent = message;
  } catch (e) {
    el("settings-status").textContent = errorMessage(e);
    if (e instanceof IdentityError && e.code === "INVALID_REFRESH") void restore();
  }
}
el("manage").onclick = () => showSettings();
settings.querySelector("button")?.addEventListener("click", () => settings.close());
settings.onclose = () => {
  ++settingsRevision;
  status = undefined;
};
button("forgot").onclick = () => openTask("reset");

function openTask(next: Task) {
  if (pending) return;
  mode = next;
  const type = titleFor[provider];
  const has = !!status?.hasPassword;
  const map: Record<Task, [string, string, Field[], string]> = {
    create: [
      `Tiếp tục với ${type}`,
      "Chưa có hồ sơ liên kết. Tạo ngay, không cần mật khẩu. Bạn có thể bỏ qua biệt danh và đổi sau.",
      ["name"],
      "Tạo tài khoản và vào sảnh",
    ],
    reset: [
      "Khôi phục tài khoản",
      "Dùng mã đã lưu trong Hồ sơ và bảo mật. Nếu có liên kết Google hoặc Facebook, bạn cũng có thể đăng nhập trực tiếp bằng cách đó.",
      ["user", "code", "new", "repeat"],
      "Đặt lại mật khẩu",
    ],
    nickname: [
      "Đổi biệt danh",
      "Tên mới được dùng trong lần vào phòng sau. Tên đăng nhập vẫn giữ nguyên.",
      ["name"],
      "Lưu biệt danh",
    ],
    password: [
      has ? "Đổi mật khẩu" : "Đặt mật khẩu",
      "Các phiên cũ và mã khôi phục cũ sẽ hết hiệu lực. Bạn sẽ ở lại trên thiết bị này.",
      has ? ["current", "new", "repeat"] : ["new", "repeat"],
      "Lưu mật khẩu",
    ],
    recovery: [
      "Tạo mã khôi phục",
      "Mã chỉ hiện một lần và sẽ thay mã cũ. Hãy lưu ở nơi riêng tư để dùng khi quên mật khẩu.",
      ["current"],
      "Tạo mã",
    ],
    code: [
      "Lưu mã khôi phục",
      `Dùng mã này cùng tên đăng nhập ${current?.username ?? ""}. Không chia sẻ mã với ai. Khi đóng bạn sẽ không xem lại được.`,
      [],
      "Tôi đã lưu mã",
    ],
    link: [
      `Liên kết ${type}`,
      `Xác nhận mật khẩu Mật Hội của @${current?.username ?? ""} rồi chọn tài khoản ${type} của bạn. Ví và lịch sử chơi được giữ nguyên.`,
      ["current"],
      `Tiếp tục với ${type}`,
    ],
    unlink: [
      `Gỡ liên kết ${type}`,
      `Bạn sẽ không đăng nhập được bằng ${type} trên hồ sơ này nữa. Các phiên khác sẽ bị đăng xuất.`,
      ["current"],
      "Xác nhận gỡ",
    ],
    others: [
      "Đăng xuất các phiên khác",
      "Các phiên còn lại sẽ không thể gia hạn. Phiên hiện tại vẫn hoạt động.",
      [],
      "Đăng xuất các phiên khác",
    ],
  };
  const [title, help, shown, action] = map[next];
  taskForm.reset();
  el("task-title").textContent = title;
  taskHelp.textContent = help;
  taskError.textContent = "";
  el("once").hidden = next !== "code";
  el("task-confirm").textContent = action;
  el("task-back").hidden = next === "code";
  el("task-back").textContent = next === "create" ? "Đã có tài khoản? Đăng nhập để liên kết" : "Quay lại";
  for (const key of fields) {
    const input = field(key);
    input.disabled = !shown.includes(key);
    const parent = input.parentElement;
    if (parent) parent.hidden = input.disabled;
  }
  field("name").placeholder = next === "create" ? "Không bắt buộc" : "Biệt danh";
  if (next === "nickname") field("name").value = current?.nickname ?? "";
  if (next === "reset") field("user").value = username.value;
  if (!task.open) task.showModal();
  if (shown[0]) field(shown[0]).focus();
  else el("task-confirm").focus();
}

function closeTask() {
  mode = undefined;
  taskForm.reset();
  for (const key of fields) field(key).value = "";
  el("code-value").textContent = "";
  el("copy-code").textContent = "Sao chép mã";
  task.close();
}

function backTask() {
  if (pending) return;
  const cancel = mode === "create";
  closeTask();
  if (cancel) {
    void identity.cancelOAuth().catch(() => {});
    showForm(false);
    error.textContent = "Đăng nhập, sau đó chọn Hồ sơ và bảo mật để liên kết.";
  }
}
task.oncancel = (e) => {
  e.preventDefault();
  backTask();
};
task.querySelector("button")?.addEventListener("click", backTask);
el("task-back").onclick = backTask;
el("copy-code").onclick = async () => {
  try {
    await navigator.clipboard.writeText(el("code-value").textContent ?? "");
    el("copy-code").textContent = "Đã sao chép";
  } catch {
    taskError.textContent = "Hãy chọn mã và sao chép thủ công.";
  }
};

taskForm.onsubmit = async (event) => {
  event.preventDefault();
  if (pending || !mode) return;
  if (mode === "code") {
    closeTask();
    return;
  }
  const action = mode;
  const old = field("current").value,
    pass = field("new").value;
  const name = field("name").value.normalize("NFKC").trim();
  const fail = (text: string, key: Field) => {
    taskError.textContent = text;
    field(key).focus();
  };
  if (!field("current").disabled && !old) return fail("Hãy nhập mật khẩu hiện tại.", "current");
  if (action === "nickname" && !name) return fail("Hãy nhập biệt danh.", "name");
  if (!field("new").disabled) {
    if (!pass.trim() || pass.length < 12) return fail("Mật khẩu mới cần ít nhất 12 ký tự.", "new");
    if (old === pass) return fail("Hãy dùng mật khẩu khác với mật khẩu hiện tại.", "new");
    if (pass !== field("repeat").value) return fail("Hai mật khẩu chưa khớp.", "repeat");
  }
  if (action === "reset") {
    if (!field("user").value.trim()) return fail("Hãy nhập tên đăng nhập.", "user");
    if (!field("code").value.trim()) return fail("Hãy nhập mã khôi phục đã lưu.", "code");
  }
  taskError.textContent = "";
  lock(true);
  button("task-confirm").disabled = true;
  let message = "",
    recovery = "";
  try {
    switch (action) {
      case "create": {
        const result = await identity.finishOAuth(name);
        if (result.kind !== "login") throw new IdentityError(409, "ACCOUNT_CHANGED");
        paint(result.account);
        closeTask();
        notice.textContent = `Chào ${result.account.nickname}! Bạn có thể chỉnh hồ sơ từ tên của mình ở góc trên.`;
        return;
      }
      case "reset": {
        const login = field("user").value.trim();
        await identity.resetPassword(login, field("code").value.trim(), pass);
        closeTask();
        username.value = login;
        password.value = "";
        el("intro").textContent = "Đã đặt lại mật khẩu. Hãy đăng nhập bằng mật khẩu mới.";
        resetErrors();
        password.focus();
        return;
      }
      case "password":
        paint(await identity.changePassword(old, pass));
        message = "Đã lưu mật khẩu. Hãy tạo mã khôi phục mới.";
        break;
      case "nickname":
        paint(await identity.rename(name));
        message = "Đã lưu biệt danh.";
        break;
      case "recovery":
        recovery = await identity.newRecoveryCode(old);
        message = "Mã khôi phục mới đã có hiệu lực.";
        break;
      case "others":
        await identity.logoutOthers();
        message = "Đã đăng xuất các phiên khác.";
        break;
      case "link": {
        const url = await identity.startOAuth(provider, old);
        field("current").value = "";
        location.assign(url);
        return;
      }
      case "unlink":
        await identity.unlink(provider, old);
        message = `Đã gỡ liên kết ${titleFor[provider]}.`;
        break;
    }
    closeTask();
  } catch (e) {
    taskError.textContent =
      e instanceof IdentityError && e.code === "INVALID_CREDENTIALS" ? "Mật khẩu hiện tại chưa đúng." : errorMessage(e);
    if (e instanceof IdentityError && e.code === "INVALID_REFRESH") {
      closeTask();
      settings.close();
      paint();
      notice.textContent = errorMessage(e);
    }
    return;
  } finally {
    lock(false);
    button("task-confirm").disabled = false;
    offerProviders();
  }
  if (recovery) {
    openTask("code");
    el("code-value").textContent = recovery;
  }
  await showSettings(message);
};

async function openLobby() {
  const flag = location.hash.slice(1);
  if (!["oauth", "oauth-failed", "oauth-cancelled"].includes(flag)) return restore();
  history.replaceState(null, "", location.pathname);
  if (flag !== "oauth") {
    await restore();
    notice.textContent =
      flag === "oauth-cancelled"
        ? "Đã hủy xác thực. Tài khoản của bạn không thay đổi."
        : "Không thể xác minh tài khoản. Hãy bắt đầu lại.";
    return;
  }
  lock(true);
  let linked = "";
  try {
    const result = await identity.finishOAuth();
    if (result.kind === "login") {
      paint(result.account);
      return;
    }
    provider = result.provider;
    if (result.kind === "new") {
      lock(false);
      openTask("create");
      return;
    }
    linked = `Đã liên kết ${titleFor[provider]}.`;
  } catch (e) {
    lock(false);
    await restore();
    notice.textContent = errorMessage(e);
    return;
  } finally {
    lock(false);
  }
  await restore();
  await showSettings(linked);
}

window.addEventListener("pageshow", (e) => {
  if (e.persisted) {
    lock(false);
    offerProviders();
    closeTask();
    dialog.close();
    settings.close();
    void restore();
  }
});
void openLobby();
