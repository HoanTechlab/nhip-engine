# Kết nối Codex với Chrome khi báo “The browser access host is unavailable”

Lỗi này nghĩa là phiên Codex không liên lạc được với dịch vụ cấp quyền truy cập trình duyệt.
Chrome vẫn có thể đang chạy và tiện ích ChatGPT vẫn có thể đã bật.

## Dán vào Codex trên máy mới

Mở Chrome bằng đúng hồ sơ đã bật tiện ích ChatGPT. Mở sẵn một thẻ trang web để dễ đối chiếu số thẻ.
Sao chép yêu cầu dưới đây vào Codex.

> Kiểm tra kết nối với Google Chrome. Nếu kênh mặc định báo “The browser access host is unavailable”,
> hãy dùng trình kết nối Chrome đi kèm ChatGPT qua `node_repl` (môi trường chạy JavaScript của Codex).
> Dùng `setupBrowserRuntime()` từ `chrome/latest/scripts/browser-client.mjs` trong gói `openai-bundled`
> đã cài trên máy. Lọc kết nối có `type === "extension"` và `family === "chrome"`.
> Gọi `browser.user.openTabs()` cho từng kết nối và chỉ báo số thẻ hoặc lỗi.
> Không in tiêu đề, địa chỉ hay nội dung thẻ, không gửi tin nhắn và không đổi quyền.
> Nếu thiếu công cụ hoặc gói Chrome, hãy cho biết thiếu thành phần nào.

**Đọc kết quả** theo hai con số. `soKetNoiChrome: 0` nghĩa là chưa tìm thấy kết nối Chrome nào.
Nếu một hồ sơ trả về `soThe: 0`, kết nối đã phản hồi nhưng không thấy thẻ nào trong hồ sơ đó.
`hoSo` là số thứ tự trong lần kiểm tra, có thể thay đổi giữa các phiên.

Nếu cần thử điều khiển Dot, mở sẵn thẻ Dot trên `chatgpt.com` rồi gửi yêu cầu riêng này.

> Dùng trình kết nối Chrome qua `node_repl` trên thẻ Dot của `chatgpt.com`. Mở trình đơn **Thêm**,
> xác nhận có mục **Máy tính của Dot** rồi nhấn Escape để đóng. Không chọn mục nào, không đọc nội dung
> trò chuyện hoặc gửi tin nhắn. Nếu có nhiều thẻ Dot, hãy hỏi tôi muốn dùng thẻ nào.

## Vì sao cách này có tác dụng?

Trong lần gặp lỗi trên Linux, Codex CLI (giao diện dòng lệnh) 0.179.0 báo lỗi khi gọi
`cua.getState()` và `cua.getBrowser({ id: "chrome" })` qua `cua_repl`, kênh điều khiển mặc định.
Tiện ích ChatGPT và chương trình kết nối cục bộ của Chrome đều đang chạy. Tuy nhiên, tiến trình
`cua_repl` thiếu thông tin kết nối `BROWSER_USE_ACCESS_*` của phiên. Mở lại ChatGPT và khởi tạo lại
`cua_repl` vẫn không khắc phục được lỗi trong phiên dòng lệnh đó.

Trình kết nối Chrome qua `node_repl` đọc được số thẻ trên ba hồ sơ. Trên thẻ Dot, Codex mở và đóng
được trình đơn **Thêm**, rồi đặt lại con trỏ vào ô **Tin nhắn**. Phép thử xác nhận khả năng điều khiển
giao diện web của Dot. Máy tính riêng của Dot chưa được kiểm tra. Kênh mặc định vẫn có thể báo lỗi ở lần sau.

## Mã kiểm tra cho Codex

Chạy trong công cụ `node_repl` của Codex, ở phiên mới. Đoạn mã dùng thư mục Codex mặc định và
gói Chrome đã cài. Nếu máy dùng `CODEX_HOME` riêng, hãy thay giá trị `codexHome` bằng thư mục đó.
Không chạy đoạn này trong bảng điều khiển của trang web.

```js
const { join } = await import("node:path");
const { pathToFileURL } = await import("node:url");
const codexHome = join(nodeRepl.homeDir, ".codex");
const client = join(codexHome, "plugins", "cache", "openai-bundled",
  "chrome", "latest", "scripts", "browser-client.mjs");
const { setupBrowserRuntime } = await import(pathToFileURL(client).href);
const agent = await setupBrowserRuntime();
const profiles = (await agent.browsers.list()).filter(
  (b) => b.type === "extension" && b.family === "chrome"
);
nodeRepl.write({ soKetNoiChrome: profiles.length });
for (const [index, profile] of profiles.entries()) {
  const hoSo = index + 1;
  try {
    const browser = await agent.browsers.get(profile.id);
    await browser.nameSession("🔎 Kiểm tra Chrome");
    const tabs = await browser.user.openTabs();
    nodeRepl.write({ hoSo, soThe: tabs.length });
  } catch {
    nodeRepl.write({ hoSo, loi: "Không lấy được danh sách thẻ" });
  }
}
```

## Nếu vẫn chưa kết nối được

- **Thiếu `node_repl`.** Chạy `codex mcp list` trong cửa sổ dòng lệnh để xem các công cụ đã cấu hình.
  Kiểm tra riêng dòng `node_repl`. Nếu phiên chỉ có `cua_repl`, hãy dùng cách qua ứng dụng ChatGPT bên dưới.
- **Không tìm thấy `browser-client.mjs`.** Kiểm tra `CODEX_HOME`. Nếu không có thư mục `latest`, thay
  `latest` trong mã bằng tên thư mục phiên bản đang dùng của gói `openai-bundled/chrome`.
  Nếu thiếu cả gói, dùng ứng dụng ChatGPT theo bước tiếp theo.
- **Không thấy kết nối Chrome.** Trong ChatGPT, mở **Settings → Computer Use** (Cài đặt → Sử dụng máy tính).
  Chọn **Google Chrome**, cài hoặc bật tiện ích ChatGPT trong đúng hồ sơ, rồi kiểm tra nút **Manage**
  (Quản lý). Mở cuộc trò chuyện mới trong ứng dụng, chọn `@Chrome` và yêu cầu đếm thẻ.
- **Báo `thread already has an active writer`.** Một phiên khác đang giữ quyền ghi vào cuộc trò chuyện.
  Dùng cuộc trò chuyện mới trong ứng dụng thay vì mở lại cùng cuộc trò chuyện đang chạy ở dòng lệnh.

Không sao chép biến cấp quyền, dữ liệu đăng nhập hay hồ sơ Chrome từ máy cũ. Các bước trên không cần mở
cổng gỡ lỗi hoặc cấp quyền truy cập mọi trang web.

Tham khảo [hướng dẫn tiện ích Chrome của OpenAI](https://learn.chatgpt.com/docs/chrome-extension)
và [báo cáo lỗi tương tự trong Codex CLI](https://github.com/openai/codex/issues/57641).
