import { IdentityError, onAccountChange, type PlayerAccount, WebIdentity } from "@bzn/net";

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

function menu(open: boolean) {
  panel.hidden = !open;
  profile.setAttribute("aria-expanded", String(open));
  if (open) logout.focus();
}

function paint(account?: PlayerAccount) {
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
    if (account?.userId !== current?.userId && dialog.open) dialog.close();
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
  username.focus();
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
window.addEventListener("pageshow", (event) => {
  if (event.persisted) void restore();
});
document.addEventListener("visibilitychange", () => {
  if (!document.hidden) void restore();
});
void restore();
