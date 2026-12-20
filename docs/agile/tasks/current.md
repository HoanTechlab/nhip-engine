# Công việc Nhip Engine

[Vòng kiểm ngày 20/12](../sprints/NHIP-ENGINE-RECOVERY-2026-12-20.md) · [Lộ trình và tiêu chí nghiệm thu](NHIP-ENGINE.md) · [Bằng chứng từng nhánh](../changes/branch-register.md) · [Kết quả đợt 2 và 3](../sprints/NHIP-ENGINE-SOCIAL-2026-12-19.md) · [Biên bản đợt 1](../sprints/NHIP-ENGINE-2026-12-19.md)

| Mã | Phạm vi | Trạng thái |
|---|---|---|
| NH-01 | Thương hiệu, kho, danh tính và bản thử | [Kho công khai và kiểm thử trên Dot](../architecture/decisions/0083-public-repo-dot.md). [Bản dựng từ Git trên Dot](../sprints/NHIP-ENGINE-DOT-2026-12-20.md) đạt 1.024/1.024 lượt đọc trên 32 phiên của hai tài khoản và qua Firefox. Bộ kiểm Java đầy đủ cần Docker |
| NH-02 | [Nhãn cho hai mã tiền](../../CURRENCIES.md) | Đạt trên ba trình duyệt. Giữ nguyên hợp đồng tiền và sổ |
| NH-03 | Lọc phòng công khai trước khi phân trang | Đạt trên danh mục 155 phòng. Ứng dụng còn lọc lại khi gặp máy chủ cũ |
| NH-04 | Đo đối chứng trước và sau thay đổi | Đủ 16 lượt hợp lệ theo cặp. Cả hai bản đạt 60 lệnh mỗi giây. Khi phát tối đa, trung vị thay đổi theo cặp là −5,14%. K7 còn mở trên hạ tầng đích |
| SG-01, SG-06 | [Đối chứng luật và hàm dùng chung](SOCIAL-GAME-EXTRACTION.md) | Giữ dấu hành vi v5, đọc lại phiếu v5 trong luật 6. Có bộ so ảnh đêm giả lập. Chưa bật hành động đêm |
| SG-02, SG-03 | Phòng chờ, quyền, nhắc lượt, trò chuyện và thoại | Thư viện dùng chung đã chạy với Gián Điệp và mẫu Nối Từ. Đủ 132 chiều thoại Gián Điệp trên 12 thiết bị giả lập |
| SG-04, SG-05 | [Hồ sơ luật, cấp phòng và nhận ghế](../architecture/decisions/0079-social-entry.md) | Kiểm gói, thử lại qua hai cổng, mất kết nối ở biên giao dịch và nâng dữ liệu thử. Từ 16 xuống 13 lệnh điều khiển |
| SG-07 | [Nối Từ 2 và 4 người](../../ENGINE-SDK.md#mẫu-nối-từ-dùng-lại-phòng-có-chủ) | Gói ngoài đã qua thử đổi cổng. 16 ván cùng 2.048 lệnh ví trong 256 giây, không mất phiên hay lệch sổ. Đã dừng tiến trình ở bốn biên ghi sát hạn trên Gián Điệp. Còn kiểm bền nhiều giờ và thiết bị thật |
| NH-05, NH-06 | [Sự kiện nhóm và phạm vi ứng dụng](../architecture/decisions/0080-directory-watch.md) | Hai nhóm qua hai cổng, phòng riêng không phát thông báo. [Gom cập nhật](../architecture/decisions/0081-directory-bursts.md) khi sảnh bận. Mất hai thông báo liên tiếp, danh sách tự khớp lại sau mỗi chu kỳ 30 giây. Một ứng dụng dùng chung tài khoản và ví |
| SG-08, SG-09 | Quyền theo giai đoạn, kênh riêng và chuyển trò | Chưa mở. Kiểm A–H trước khi cho phép hành động kín và chỉ làm SG-09 khi có nhu cầu |
| NH-07, NH-08 | Bạn bè, tổ đội, giải đấu và tài sản tùy chọn | Trong lộ trình sau phần kiểm chứng. Giữ hai mã tiền như đã chốt |

Không đưa kho thử hoặc sảnh công khai vào hệ thống tiền thật. Không sửa lịch sử cũ.
