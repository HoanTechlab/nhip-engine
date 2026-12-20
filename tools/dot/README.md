# Dựng và kiểm tra gói Nhip Engine cho Dot

Gói cho người thử dùng [DOT.md](DOT.md). Các bước dưới đây dành cho người dựng gói từ gốc kho mã. Mọi đầu ra cục bộ thuộc `local/` và được Git bỏ qua.

Theo [quyết định 0083](../../docs/agile/architecture/decisions/0083-public-repo-dot.md), thực hiện các lệnh
dựng và kiểm tra bên dưới trên **máy đám mây của Dot**. Ghi riêng mốc Git của công cụ và bản gói thực chạy.

## Đo nhiều phiên trên Dot với gói r2

Từ gốc bản sao đã cập nhật, dùng Python 3.12 trong môi trường riêng. Bộ đo sinh mã giao thức từ
kho vào thư mục tạm, xóa khi chạy xong. Không cần Docker hoặc trình duyệt cho bài này.

```bash
python3 -m venv local/dot-load
source local/dot-load/bin/activate
python3 -m pip install -r tools/dot/load/requirements.txt
python3 -B -m unittest discover -s tools/dot
bash tools/dot/load.sh --test
```

Kiểm kê cổng. Kiểm gói và chạy tự kiểm theo [DOT.md](DOT.md). Mỗi lượt đo cần một tiến trình
`python3 run.py` mới trong gói r2, dữ liệu mới và hai tài khoản thử chưa có phiên khác.
Xác nhận cổng sảnh do tiến trình vừa tạo nắm giữ trên `127.0.0.1` và `/health` đã sẵn sàng.
Ở cửa sổ có môi trường Python trên, gán `PORT` bằng số cổng sảnh vừa nhận, rồi chạy từ gốc kho.

```bash
bash tools/dot/load.sh --port "$PORT" --sessions 32 --seconds 16 --play
```

- Chọn 2, 4, 8, 16 hoặc 32 phiên giữa hai tài khoản 21 và 22, chia đều qua hai đường
  `/ws/a` và `/ws/b`. Tối đa tám phiên cho mỗi cặp tài khoản và cổng.
- Mỗi giây, từng phiên đọc một lượt bốn phòng và cả hai số dư. Ví ban đầu phải có 1.000 VIN,
  80 XU và không có khoản giữ. Ví dụ trên cần đủ 1.024 lần đọc đã xác minh.
- Kết quả JSON ghi thời gian bằng mili giây. `p50` và `p99` là các mốc bao phủ 50% và 99%
  số mẫu theo thứ tự tăng dần. `pair_from_schedule` tính từ nhịp dự kiến tới khi nhận đủ hai
  phản hồi hợp lệ, bao gồm thời gian chờ của công cụ. Mã thoát khác 0 khi gặp lỗi hoặc trễ
  một nhịp. Dùng `phase`, `error` và `reads_verified` để xác định phần đã chạy.
- `--play` gửi lại cùng mã giữ ghế và vào bàn, chơi một ván qua hai cổng rồi kiểm ví trên
  mọi phiên. Kỳ vọng 1.009 và 990 VIN, mỗi ví vẫn có 80 XU. Ván này nằm ngoài mẫu đo.
  `run.py --self-test` kiểm sổ riêng trên một ván độc lập.
- Dừng bằng Ctrl+C, kiểm tra lại tiến trình và các cổng trước khi đổi mức tải. Báo số phiên,
  số tài khoản và số mẫu thực nhận. Không dùng số liệu này để công bố sức chứa người chơi.

## Dựng lại từ Git trên Dot khi đã có gói r2

Nếu Dot thiếu Docker nhưng đã có r2 chuẩn, có thể dùng lại Java 25, PostgreSQL 18.7 và NATS
2.15.3 của gói. Cần `javac` và `jar` của JDK 25 trong `PATH`, công cụ JavaScript theo kho và Python 3.12 trên Linux
x86-64. Dùng bản sao Git sạch và giữ riêng gói ban đầu. Ví dụ này đặt thư mục đã giải nén ở
`local/r2-goc/Nhip-Engine-Dot`. Đối chiếu danh mục với [biên bản của gói gốc](../../docs/agile/sprints/NHIP-ENGINE-DOT-2026-12-20.md)
trước khi chạy. Kiểm kê cổng trước từng nhóm lệnh.

```bash
(
  set -euo pipefail
  r2=local/r2-goc/Nhip-Engine-Dot
  test ! -e local/Nhip-Engine-Dot-r2-linux-x64.zip
  test ! -e local/Nhip-Engine-Dot-r2.md
  test ! -e local/dot-native
  (
    cd "$r2"
    echo '0f680aa6f00c5354eb88e4125543a65c84f613696bdfa333ad26806b84eca712  SHA256SUMS' | sha256sum -c -
    sha256sum -c --quiet SHA256SUMS
    python3 run.py --check
  )
  mkdir local/dot-native
  cp -R "$r2"/runtime/{java,pg,nats-server,nats-LICENSE,postgresql-COPYRIGHT} local/dot-native/
  pnpm install --frozen-lockfile
  ./gradlew :server:services:cell:installDist
  bash tools/dot/build-java.sh
  bash tools/dot/build-web.sh
  python3 tools/dot/pack.py
)
```

Không chép thư viện dịch vụ `runtime/lib` hay giao diện `web` từ gói cũ. Giải nén ZIP mới ở
thư mục khác, ghi lại mã Git, mã SHA-256 của ZIP và danh mục vì cả hai ZIP đều mang tên r2. Chạy lại kiểm tra gói, tự kiểm
sổ và đo nhiều phiên trên bản vừa dựng. Bộ kiểm tích hợp Java đầy đủ vẫn yêu cầu Docker.

## Dựng cả bộ chạy nền khi có Docker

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
