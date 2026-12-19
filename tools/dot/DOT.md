# Nhip Engine trên Dot · Bản thử r2

**Dot hãy tự kiểm tra môi trường, chạy thử trọn một ván rồi mở sảnh riêng cho người dùng.** Làm lần lượt các bước dưới đây. Báo kết quả thực đo và đường dẫn thật có thể mở. Nếu chỉ kiểm thử được phần máy chủ, ghi rõ phần nào chưa chạy.

Đây là bản thử độc lập cho hai người chơi và bốn phòng. Ví dùng hai loại tiền thử, mặc định là VIN và XU. Khi chạy sảnh có thể đặt biến `BZN_CURRENCY_DISPLAY` thành `1|Vàng|Gold|G|🪙;2|Ngọc|Gems|N|💎` để đổi nhãn. Phần kiểm sổ vẫn dùng mã gốc. Mỗi lần chạy tạo mới cơ sở dữ liệu, khóa và phiên. Không nhập tài khoản, tiền hay dữ liệu thật. Không kết nối tới hệ thống đang vận hành.

## 1. Kiểm tra nơi chạy

- Tìm môi trường Linux x86-64 có glibc từ 2.34, Python từ 3.9 kèm thư viện chuẩn, quyền chạy chương trình, tạo tiến trình con, ghi thư mục tạm và kết nối TCP nội bộ. Nếu dùng Windows, có thể chạy trong WSL2 với Linux đáp ứng các điều kiện trên.
- Nên có 2 GB RAM, 1 GB đĩa trống, trong đó ít nhất 512 MiB trống ở vùng tạm. Ưu tiên phiên không có quyền quản trị. Bản chạy đã kèm Java 25, PostgreSQL 18.7, NATS 2.15.3, máy chủ và giao diện. Không cần tải thêm thư viện, cài Docker hay dựng lại mã nguồn.
- Nếu Dot chỉ hiển thị trang tĩnh, dùng ARM, macOS hoặc cấm tiến trình con, tìm một môi trường Linux riêng tương thích đã được phép sử dụng. Nếu không có, dừng và báo điều kiện còn thiếu. Mở thẳng HTML sẽ không chạy được ví và phòng.
- Dùng thư mục trống. Nếu ZIP đã được giải nén, vào thư mục chứa cả `run.py`, `DOT.md` và `SHA256SUMS`. Nếu chưa, chạy hai dòng đầu từ nơi có tệp ZIP.

```bash
python3 -m zipfile -e Nhip-Engine-Dot-r2-linux-x64.zip unpacked
cd unpacked/Nhip-Engine-Dot
python3 run.py --check
```

Chỉ tiếp tục khi thấy `CHECK OK`. Lệnh kiểm tra mã SHA-256 từng tệp, khả năng chạy các thành phần, vùng tạm và cổng nội bộ. Nếu sai mã băm, giải nén lại từ bản gốc vào thư mục mới. Nếu thiếu quyền thực thi, dùng nơi được phép chạy chương trình. Không sửa danh mục mã băm để bỏ qua lỗi.

## 2. Chạy kiểm thử tự động

```bash
python3 run.py --self-test
```

Lệnh mở hai kết nối WebSocket để hai người vào sảnh qua hai cổng khác nhau, kiểm tra bốn phòng, quyền chat và thu hồi tin, giữ ghế nhanh và kiểm số dư trước khi mua, gửi lại cùng lệnh ký quỹ, chơi một ván, kiểm tra lựa chọn riêng và đối soát sổ ví. Lệnh tự dừng và dọn phiên thử. Chỉ coi là đạt nếu mã thoát bằng 0 và có dòng sau.

```text
PASS rooms=4 VIN21=1009 VIN22=990 {"hands":1,"fees":1,"discrepancies":0,"pending":0,"imbalances":0,"escrow":0}
```

Một ván có phí 1 VIN. Không còn tiền ký quỹ, giao dịch chờ hay sai lệch. Đây là phép thử chức năng, không đo sức chịu tải. Nếu thất bại, ghi bước lỗi và thông báo đã lược thông tin nhạy cảm. Không công bố sảnh chưa đạt.

## 3. Mở sảnh riêng

Khởi động phiên mới trong một cửa sổ lệnh có thể giữ chạy. Chương trình kiểm kê và tự tìm cổng trống trên `127.0.0.1`. Không dừng dịch vụ đang chiếm cổng.

```bash
python3 run.py
```

Đợi dòng **SẢNH SẴN SÀNG**. Mở đúng địa chỉ được in ra trên máy chạy. Kiểm tra địa chỉ ở dòng **Kiểm tra** bằng trình duyệt hoặc lệnh dưới đây trong cửa sổ thứ hai, thay `URL_KIEM_TRA` bằng địa chỉ thực gồm cả đuôi `/health`.

```bash
python3 -c 'import sys,urllib.request as u; print(u.urlopen(sys.argv[1], timeout=5).read().decode())' URL_KIEM_TRA
```

Chờ phản hồi HTTP 200 có `"ready": true` và `"demo": true`. Nếu đang khởi động, thử lại vài lần. Kiểm tra bằng `ss -ltnp` nếu có công cụ này. Cổng sảnh phải do chương trình Python vừa mở sở hữu và chỉ lắng nghe nội bộ.

### Khi trình duyệt nằm ngoài máy chạy Dot

- Địa chỉ `127.0.0.1` chỉ dùng trên máy chạy dịch vụ. Nếu Dot có chức năng xem trước **riêng tư, có xác thực**, lấy địa chỉ HTTPS dành riêng cho ứng dụng và chọn một cổng nội bộ còn trống. Có thể dùng ngay lệnh dưới đây thay cho lệnh mở sảnh mặc định. Nếu đã chạy, dừng đúng phiên bằng Ctrl+C trước khi đổi cấu hình.
- Đặt `PORT` bằng số cổng đã kiểm tra, `ORIGIN` bằng địa chỉ đầy đủ dạng `https://ten-mien` có thể kèm cổng, không kèm đường dẫn hay dấu gạch chéo cuối.

```bash
python3 run.py --port "$PORT" --origin "$ORIGIN"
```

Chuyển tiếp toàn bộ địa chỉ gốc đến cổng sảnh nội bộ, giữ nguyên đường dẫn, tiêu đề Host phù hợp và Origin của trình duyệt. Cho phép nâng cấp WebSocket ở `/ws/a`, `/ws/b`. Không chuyển tiếp riêng PostgreSQL, NATS hay các cổng Java. Tham số `--origin` chỉ chấp nhận nguồn đã chỉ định ngoài địa chỉ nội bộ, không tự tạo đường hầm hay xác thực.

Kiểm tra lại `/health` và cả hai người chơi qua đường dẫn xem trước rồi mới gửi đường dẫn cho người dùng. Nếu không có chế độ xem riêng, báo rõ giới hạn và kết quả chạy nội bộ. Không mở cổng công cộng. Ai truy cập được sảnh đều có thể dùng cả hai tài khoản thử.

## 4. Thử bằng tay

Mở trang chính. Máy tính hiển thị hai sảnh cạnh nhau. Trên điện thoại, chuyển giữa **Người chơi 21** và **Người chơi 22**. Có thể dùng **Mở thẻ riêng** để xem cùng tài khoản trên hai thẻ. Mỗi người bắt đầu với **1.000 VIN và 80 XU**.

| Bước | Thao tác | Kết quả cần thấy |
| --- | --- | --- |
| 1 | Vào **Đấu trí** ở cả hai sảnh | Mỗi bên có thể chọn ghế |
| 2 | Người 21 chọn ghế 1, người 22 chọn ghế 2. Mỗi người xác nhận 20 VIN | Mỗi ví còn 980 VIN khả dụng |
| 3 | Trong 4 giây, người 21 chọn **Giấy**, người 22 chọn **Đá** | Người 21 nhận lại 29 VIN, người 22 nhận 10 VIN |
| 4 | Chờ kết quả, mở ví nếu cần | Người 21 có 1.009 VIN, người 22 có 990 VIN, phí 1 VIN |

**Thử các chức năng quản lý mới**

- Chọn **Tìm ghế · Đấu trí** ở hai sảnh để thử ghép tự động thay cho hai bước chọn phòng và ghế. Quan sát 1.000 VIN trước khi xác nhận. Sau ván, mở **Lịch sử giao dịch đã ghi sổ** dưới số dư, chọn VIN, sao chép một mã rồi tra lại. Thử XU để kiểm tra tách loại tiền.
- Người 22 gửi một tin tại **Trò chuyện ở sảnh**. Hai người đều đọc được. Người 21 mở **Quản lý chat** của sảnh, nhập lý do và mã 22, chọn **Tắt tiếng 5 phút**. Thử gửi lại ở sảnh, sau đó vào cùng phòng Bộ đếm và nhắn ở đó. Chờ tối thiểu một giây giữa các tin. Kiểm tra người 22 vẫn nhắn được trong phòng.
- Người 21 mở tiếng cho 22 tại sảnh. Nhập lý do rồi bấm **Thu hồi** bên cạnh tin. Tin phải biến mất ở cả hai màn hình. Trong phòng cũng có bộ quản lý riêng. Rời phòng để kiểm tra dừng nhận tin. Vào lại sẽ đọc được lịch sử còn lưu, tối đa 50 tin gần nhất.
- Chỉ tài khoản 21 của bộ thử được cấp quyền quản lý chat. Hai tài khoản đều không có quyền vận hành máy chủ hoặc duyệt hoàn tiền. Không chia sẻ sảnh công khai.

Nếu hòa hoặc thiếu lựa chọn, mỗi người được hoàn 20 VIN. Thử thêm **Bộ đếm** để kiểm tra ghế, trò chuyện và đồng bộ, **Tức thời** để theo dõi lượt chi 10 VIN và nhận lại 2 VIN, **Ván chung** để quan sát 10 VIN đang giữ. Ván chung là phòng thử thủ công và không tự quyết toán.

## 5. Bàn giao và dừng

Báo môi trường, kết quả `CHECK OK`, dòng `PASS`, trạng thái sảnh, đường dẫn riêng đã kiểm tra và các phần chưa kiểm chứng. Giữ phiên chạy cho người dùng thử khi nền tảng cho phép. Không đưa mật khẩu, mã phiên, nhật ký thô hay thông tin định danh máy vào báo cáo.

Dùng Ctrl+C hoặc gửi SIGTERM cho đúng tiến trình `run.py` để dừng. Chương trình dọn các dịch vụ và dữ liệu tạm của phiên. Mở lại để đưa hai ví về số dư ban đầu. Tải lại trang trong cùng phiên vẫn dùng số dư hiện tại.
