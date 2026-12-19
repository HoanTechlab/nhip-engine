# Đổi tên hai loại tiền của Nhip Engine

Người vận hành cấp một biến môi trường cho tất cả tiến trình phục vụ danh sách phòng. Ví dụ với máy chủ thử ở gốc kho mã, sau khi kiểm kê cổng cục bộ và chuẩn bị môi trường theo [hướng dẫn](../README.md).

```bash
ss -ltnp
export BZN_CURRENCY_DISPLAY='1|Vàng|Gold|G|🪙;2|Ngọc|Gems|N|💎'
pnpm --filter @bzn/web-check demo:lobby
```

Với bản Dot đã giải nén, đặt cùng biến trước khi chạy `python3 run.py`. Không đặt biến hoặc đặt rỗng để dùng VIN và XU như trước. Biến chỉ chứa văn bản công khai.

| Trường theo thứ tự | Giá trị |
|---|---|
| Mã | Mỗi mã 1 và 2 xuất hiện đúng một lần, thứ tự hai dòng tùy chọn |
| Tên tiếng Việt, tên tiếng Anh | Mỗi tên từ 1 đến 40 ký tự Unicode. Hai loại phải phân biệt được ở từng ngôn ngữ |
| Ký hiệu | Từ 1 đến 8 ký tự, dùng khi hiển thị số tiền và các nút chi. Không trùng giữa hai mã |
| Biểu tượng | Tối đa 12 ký tự, có thể để trống sau dấu phân cách cuối. Chỉ hiển thị chữ, không tải ảnh ngoài |

Dấu `|` ngăn cách các trường. Dấu `;` ngăn cách hai loại tiền. Không dùng hai dấu này trong nội dung. Cấu hình sai làm dịch vụ từ chối khởi động. Kiểm trên cụm thử trước, cập nhật đồng nhất các nút rồi khởi động lại theo quy trình bảo trì. Tránh phục vụ đồng thời hai danh mục khác nhau. Khi quay lui, bỏ biến hoặc trả về cấu hình trước và khởi động lại. Không chạy chuyển đổi dữ liệu.

## Ứng dụng

Máy chủ cấp `LobbyListResponse.currencies` ở trang đầu. Máy khách cũ bỏ qua trường bổ sung. Máy chủ cũ hoặc cấu hình mặc định trả danh mục rỗng. Ứng dụng lấy đủ các trang thuộc phiên hiện tại rồi thay danh mục. Khi nối lại, sảnh tải danh mục mới. Bản thử dùng tên và biểu tượng ở thẻ ví cùng bộ chọn lịch sử, dùng ký hiệu ở số tiền, hũ, phí và bàn.

```ts
import { currencyLabel } from "@bzn/net";

const { name, symbol, icon } = currencyLabel(shell.currencies.get(), balance.currency, "vi");
```

Dùng mã trong `balance.currency` khi gửi lệnh. Không suy ra mã từ tên, ký hiệu, vị trí trong mảng hoặc ngôn ngữ. Mã 1 và 2 vẫn hạch toán như cũ. Một tài khoản giữ [một ví](agile/architecture/decisions/0074-player-account.md) xuyên trò. Tính năng này không cấp quyền dùng ví, thêm loại tiền, thay đổi số dư hoặc nối ví vào Mật Hội.
