# Biên bản hoàn thiện lõi

[Kế hoạch và điều kiện nghiệm thu](../architecture/ENGINE-CORE-2026-12-15.md). Các mốc bên dưới ghi kết quả cục bộ. Chưa cấp chứng nhận tải hoặc vận hành thật.

## Điểm xuất phát

Ở `1715681`, mô phỏng xác nhận giữ tiền ngay sau từng yêu cầu cho thấy vé 10.001 bị giới hạn dù không còn lệnh chờ. Bộ đo `CellDrill` chỉ lập lịch tối đa 1.200.000 lượt. Với 612.000 lượt giả lập và 6.000 lượt bỏ, bộ chấm cũ vẫn cho qua ở 10.100 giao dịch mỗi giây. Đây là ba trường hợp cần kiểm lại sau sửa.

## K1 · Bộ đo và chấm ví

Nền `840122a`. Kiểm chương trình bằng `python3 -B -m unittest discover -s deploy/cell-local` và hai lớp Java `DrillWindowsTest`, `FixedRateLoadTest`. Đã kiểm bỏ lượt, lỡ lịch, ngưỡng 20 ms, cửa sổ thiếu, một cửa sổ xấu, biên 300 giây và đọc biên nhận sang lô 20.001.

Mô phỏng đồng hồ với 96 MiB bộ nhớ Java cho phần lập lịch và thống kê, 73.440.000 lượt trong 24 cửa sổ, 40 lượt hoàn tất muộn được tính vào độ trễ nhưng không tăng thông lượng. Phép này không chạy cơ sở dữ liệu. Với PostgreSQL 18.7 cục bộ bật ghi bền, 2.000 người thử, bốn làn, 600 giao dịch mỗi giây trong 12 giây, đủ 7.200 mã, 9.349 lệnh, 7.196 giao dịch trong lịch, 4 sau lịch. Không có mã thiếu, lỡ lịch, từ chối hay lệch sổ. p99 lệnh 18,362 ms. Phân vị trên 20 ms đã được tăng độ phân giải sau lượt ngắn. Đây là kiểm chức năng bộ đo.

Dùng `BZN_T55_GATE=screen` với 1.800 giây hoặc `BZN_T55_GATE=full` với 7.200 giây, `BZN_T55_RATE=10200`, đặt một giá trị `BZN_T55_CLIENTS` và số giây qua `BZN_T55_SECONDS`. Dùng ảnh đo và công cụ cùng mã. Kiểm tài nguyên trước khi dùng lệnh T-S5-5 của cụm đo chuyên biệt. Chưa chạy Q1 dài hoặc xác nhận mục tiêu công suất. Không đưa kết quả ngắn vào biên bản nghiệm thu L3.

## K3a · Phân quyền trò chuyện theo kênh

Nền `d87389c`. Đạt kiểm tra PostgreSQL và NATS với LobbyRoutesTest, thư viện qua hai cổng ở lobby.it.ts, kiểm kiểu và hai ca Chromium ở room-wallet.spec.ts. Có thử từ chối sai quyền, sai kênh, lọc cụm từ cấm, tắt và mở tiếng, thu hồi, rời phòng, không lẫn tin, hiển thị văn bản có thẻ như chữ thường và không đổi sổ vì chat. Tài khoản 21 có quyền quản lý ở bộ thử RoundFixture. Cần đo riêng chi phí phát rộng ở tải thật.

## K2 · Ghi nhật ký theo lô và giới hạn độc lập theo ván

Nền `35342cb`. Đạt kiểm thử cụm, lưu nhật ký và môi trường chạy. RoomCapacityTest mô phỏng 50.000 tài khoản và 100.000 vé cùng ván, từ chối vé 100.001, trả kết quả cũ cho mã lặp, đổi chủ và phát lại. Kiểm riêng mất phản hồi trước và sau khi ghi, từ chối 64 lệnh và mốc khóa. JournalSchemaTest kiểm thứ tự, quyền, bảo trì khi ghi lô trên PostgreSQL. Mô phỏng với ví trả lời ngay chưa đo công suất L2, thời gian phục hồi thực hoặc bộ nhớ trên máy chuẩn.

## K3 · Tìm và giữ ghế đúng điều kiện

Nền `d747218`. Đạt LobbyRoutesTest, RoomCatalogTest, kiểm kiểu, lobby.it.ts với hai cổng và ca hai người của room-wallet.spec.ts trên Chromium. Hai người cùng tranh chỗ cuối được xếp sang hai phòng. Kiểm hết ghế, thay điều kiện, hết hạn, lấy lại chỗ sau mở danh mục trên thiết bị khác, thử đọc ghế trước khi vào và số dư chưa giảm trước khi xác nhận.

## K4 · Kiểm quyền chơi và ngừng nhận tại phòng

Nền `08e7c22`. Đạt LobbyRoutesTest và GatewayIntegrationTest. Có kiểm chặn, mở, thu hồi, mã cũ, người khác, ghế và chat, không đóng khi còn chủ, đóng và mở khi đã dừng, số thao tác lưu vết. Chưa kiểm tải khi thu hồi hàng loạt. Các hàm vận hành dành cho công cụ nội bộ, không có giao diện quản trị công khai.

## K5 · Tra sổ cá nhân và phê duyệt hoàn giao dịch thử

Nền `d93070d`. WalletTransfersTest và TableEscrowTest đạt với PostgreSQL. Kiểm hai danh tính riêng, không tự duyệt, sai quyền, hạn mức ngày, không hoàn hai lần, hai lệnh tranh số dư, chủ cũ, khôi phục, kiểm sổ và tài khoản trung chuyển. Người ngoài tra mã gốc không thấy bút toán. Kiểm tra hai cổng, Chromium hiển thị và tìm bút toán đã ghi. Chưa có quyền phát hành tiền hay cấu hình hạn mức thật.

## K6 · Tách xử lý bàn khi chờ ví

Nền `65d2610`. TableJobsTest giữ một việc treo trong hai suất trong khi 256 việc của bàn khác hoàn tất, kiểm không nhận trùng, đủ tải và dừng. Đây là mô phỏng tại bộ lập lịch. Chưa thực hiện diễn tập nhiều máy với ví thật bị chậm.

Chạy riêng `boundTest --tests '*sameHotAccountWithDefaultBatching*'` trên ví mặc định, PostgreSQL ghi bền cục bộ. Một tài khoản, 372 lệnh mỗi giây trong 60 giây. Hoàn tất 22.320 trong 22.320 mã mới, không từ chối, 22.316 trong phút đo, 4 lệnh cuối trong 8 ms sau ngừng gửi. Hàng chờ quan sát tối đa 18, 11.595 lô. p50 7,869 ms, p95 11,384 ms, p99 16,793 ms, tối đa 60,802 ms. Đạt kiểm số dư và bất biến sổ. Mức cũ 10.674 lệnh bị từ chối là trên tổng 22.320 mã ở bài ép quá tải T-BOUND tắt gom lệnh. Đối chứng hiện tại là T-NORMAL, không suy ra năng lực cực đại hay xác nhận L3.
