# Dựng và kiểm tra gói Nhip Engine cho Dot

Gói cho người thử dùng [DOT.md](DOT.md). Các bước dưới đây dành cho người dựng gói từ gốc kho mã. Mọi đầu ra cục bộ thuộc `local/` và được Git bỏ qua.

## Dựng

Dùng Linux x86-64 glibc 2.36, JDK 25 có `jlink`, bộ công cụ JavaScript theo kho mã, Python 3.9+, trình biên dịch C, Make, Bison, Flex, M4, binutils, curl, tar, bzip2 và Docker. Cần bản giấy phép Apache 2.0 chuẩn của Debian. Dùng phiên làm việc mới hoặc thư mục đầu ra còn trống.

```bash
pnpm install --frozen-lockfile
./gradlew :server:services:cell:installDist
bash tools/dot/native.sh
bash tools/dot/build-java.sh
bash tools/dot/build-web.sh
python3 tools/dot/pack.py
```

- `native.sh` kiểm mã SHA-256 của mã nguồn PostgreSQL và chương trình NATS. Lệnh chỉ lấy tệp NATS từ ảnh đã ghim, không chạy dịch vụ Docker. Có thể dùng lại `local/dot-native` cho các lần đóng gói kế tiếp khi phiên bản không đổi.
- `build-java.sh` ghép bộ dữ liệu thử, luật hai ghế và hai kết nối thử với thư viện dịch vụ. `DotMain` chỉ cấp phiên cho 21 và 22 qua kênh riêng với tiến trình cha. Không đưa máy chủ quản trị của bộ kiểm thử vào bản chạy.
- `build-web.sh` dựng giao diện sảnh. `pack.py` chỉ lấy tài nguyên cần dùng, tạo danh mục mã băm, đọc lại ZIP và in mã SHA-256 cho hai tệp bàn giao.
- Hai tệp là `local/Nhip-Engine-Dot-r2-linux-x64.zip` và `local/Nhip-Engine-Dot-r2.md`. Tệp hướng dẫn bên ngoài trùng với `Nhip-Engine-Dot/DOT.md` trong ZIP.

## Kiểm tra trước khi giao

Kiểm kê cổng bằng `ss -ltnH`. Dùng thư mục trống, làm theo [DOT.md](DOT.md) từ bản ZIP, đối chiếu số dư và kết quả kiểm sổ. Khi sảnh đã sẵn sàng, kiểm tra `ss -ltnp`, thử địa chỉ kiểm tra sức khỏe và chỉ dùng địa chỉ cục bộ mà lệnh in ra.

Có thể chạy kiểm thử trình duyệt tự động nếu đã cài Playwright và trình duyệt tương ứng. Từ gốc kho, trong cửa sổ lệnh thứ hai, đặt biến `DEMO` bằng địa chỉ sảnh cục bộ có dấu gạch chéo cuối. Dùng cùng giá trị [`BZN_CURRENCY_DISPLAY`](../../docs/CURRENCIES.md) ở cả hai cửa sổ hoặc bỏ biến ở cả hai để thử nhãn mặc định. Mỗi trình duyệt cần một phiên sảnh mới để bắt đầu với hai ví đủ 1.000 đơn vị mã 1.

```bash
export DEMO
cd client/packages/web-check
ENGINE=chromium node --input-type=module < ../../../tools/dot/probe.mjs
```

Thay `chromium` bằng `firefox` hoặc `webkit` để kiểm tra thêm. Bài thử xác nhận phiên từ nguồn lạ bị từ chối, mã chạy máy chủ không được phục vụ qua web, hai tài khoản hiện đủ bốn phòng, số dư cuối ván đúng và màn hình hẹp chuyển được giữa hai người. Dừng từng phiên bằng Ctrl+C và kiểm tra các cổng vừa cấp đã được giải phóng.
