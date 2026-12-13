# ADR-0022. Phạm vi và điều kiện phát hành bộ máy trò chơi 1.0

- Ngày: 13/12/2026. Trạng thái: định hướng triển khai, chưa phải biên bản nghiệm thu.
- Bổ sung [0021](0021-engine-modules.md); cụ thể hoá [0013](0013-client-engine-cocos.md) và
  [0015](0015-client-int64-representation.md). Giữ nguyên phạm vi nghiệm thu một máy của [0017](0017-p0-conditional-acceptance.md).

## Bối cảnh

Hai trò mẫu đã chứng minh có thể nạp luật riêng. Điều đó chưa chứng minh một nhóm khác có thể viết trò mới,
đổi máy chủ phòng và đồng bộ mọi màn hình mà không sao chép mã kết nối hoặc tự giữ tiền. Kế hoạch 2.1 có
sáu kiểu nghiệp vụ. Ở `fb36896` mới có hai kiểu trong số đó và một kiểu trạng thái không tiền bổ sung.

## Quyết định

- Sản phẩm gồm engine (bộ máy dùng chung) phía máy chủ, giao thức, các dịch vụ nền, thư viện client
  (phía ứng dụng), khung sảnh mẫu và công cụ làm trò mới. Tách giao diện thương mại, luật sản phẩm,
  phát hành từng trò và chuyển dữ liệu cũ thành dự án sau. Mã cũ chỉ là tài liệu về luồng nghiệp vụ.
- Hỗ trợ lần lượt lượt tức thời, ván chung, phiên nhiều bước, bàn có ghế, ván có nhà cái và kỳ theo lịch.
  `StateRules` vẫn dành cho lệnh không tiền. Lõi quản lý thứ tự, thời gian, ghi bền, quyền đọc và tiền;
  module (gói luật nạp riêng) chỉ tính quyết định từ đầu vào do lõi cấp. Không cho gói luật tự gọi ví.
- Mỗi kiểu bàn giao cùng gói Java, giao thức, SDK (bộ phát triển ứng dụng) TypeScript, một mẫu tự viết,
  phép thử chuyển chủ và hướng dẫn. Có bài kiểm tạo mẫu thứ hai ngoài cây mã lõi chỉ bằng gói đã đóng.
- Chọn Cocos Creator 3.8.8 cho lớp hiển thị thử; không để lõi TypeScript phụ thuộc Cocos. Dùng `bigint`
  (số nguyên độ chính xác tuỳ ý) cho tiền và số thứ tự 64 bit theo 0015. Thay điều kiện thiết bị vật lý
  của 0013/0015 bằng bản dựng chạy trên thiết bị ảo Android và iOS có ghi cấu hình. Chạy trình duyệt
  không thay cho bản dựng di động. Không chạy trình biên tập Cocos trên máy phát triển hiện tại.
- Bản thử cục bộ đủ cho người viết trò bắt đầu tích hợp. Chỉ gọi là 1.0 khi các phép thử độc lập về
  độ bền, tải, vận hành, tương thích và ứng dụng đều đạt. Không đánh đồng 1.0 với cho phép dùng tiền thật.

## Hệ quả và cách kiểm

Thêm việc cho thư viện ứng dụng ngay từ đợt đầu. Đổi lại, việc tạo trò không bị buộc vào một máy chủ,
một thư viện đồ họa hay một bản mã nguồn cụ thể. Kiểm cài từ thư mục trống, nạp hai trò trên một kết nối,
chuyển chủ lúc mất phản hồi và đối chiếu ví ở hai màn hình. Kiểm cả trường hợp bỏ toàn bộ trò mẫu.
Các cổng và điều kiện dừng nằm trong [kế hoạch 1.0](../ENGINE-1.0-PLAN.md).
