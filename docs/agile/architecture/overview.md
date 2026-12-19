# Nhip Engine · Kiến trúc đích

Nền tảng cho nhà phát triển trò chơi nhiều người. Một nhóm có thể thử trò theo lượt, không cần cấp ví. Cùng bộ công cụ cũng phục vụ trò có giao dịch khi bật đầy đủ dịch vụ và quyền. Đây là bản đồ năng lực, mỗi dòng có thể dùng nhiều thư viện hoặc tiến trình.

| Nhóm và phạm vi đích | Đã có ở `5abf4bb` | Khoảng trống cần kiểm chứng |
|---|---|---|
| Lõi (Core) | [Kết nối, phiên](decisions/0002-netty-42-gateway.md), [định danh](decisions/0075-player-access.md), [phòng](decisions/0062-hosted-rooms.md), sự kiện, đồng bộ trạng thái, [mở rộng luật từng phòng](decisions/0021-engine-modules.md) | Không gian ứng dụng (Zone), nhóm phòng (Room Group), quyền nhận sự kiện theo phạm vi và phần mở rộng cấp ứng dụng |
| Dịch vụ trò chơi (Game Services) | [Ghép trận và xếp hạng mùa](decisions/0063-ranked-team-replay.md), trò chuyện, [thoại](../../VOICE.md), lời mời | Quan hệ bạn bè, tổ đội theo người qua nhiều phòng và giải đấu |
| Dịch vụ tùy chọn (Optional Services) | [Ví chung](decisions/0074-player-account.md), số dư theo loại, giữ và chốt tiền, chế độ chơi vui | Danh mục tiền tệ cấu hình được, kho vật phẩm, quy tắc phát và tiêu tài sản |
| Hạ tầng (Infrastructure) | Xử lý phân tán, nhật ký, chuyển chủ, phục hồi, giám sát và lệnh vận hành | Công cụ quản trị theo quyền, [nghiệm thu trên hạ tầng đích](../../ENGINE-QUALIFICATION.md) |
| Bộ công cụ phát triển (Developer SDK) | [Thư viện máy chủ Java và ứng dụng TypeScript](../../ENGINE-SDK.md), gói luật mẫu, mô phỏng và đo tải | Mẫu trò thứ hai dùng lại phòng, bộ kiểm quyền và hướng dẫn nâng cấp độc lập |

## Kết quả sau ba đợt

[Kiểm chứng ngày 19/12](../sprints/NHIP-ENGINE-2026-12-19.md) bổ sung ba khả năng so với mốc trên. Máy chủ cấp [nhãn tiền cho mã 1 và 2](../../CURRENCIES.md), sảnh lọc phòng công khai theo trò trước khi chia trang và [bộ công cụ có mẫu Nối Từ](../../ENGINE-SDK.md#mẫu-nối-từ-dùng-lại-phòng-có-chủ).

[Đợt 2 và 3](../sprints/NHIP-ENGINE-SOCIAL-2026-12-19.md) bổ sung khung giao diện chung, gói hàm lượt, hồ sơ luật, [ghi phòng và ghế cùng giao dịch](decisions/0079-social-entry.md) và [theo dõi danh mục theo trò](decisions/0080-directory-watch.md) với [giới hạn lượt đọc](decisions/0081-directory-bursts.md). Vẫn giữ hai mã tiền. Kho vật phẩm, quyền theo giai đoạn kín và cách ly nhiều ứng dụng chưa có trong bản này.

## Ranh giới cần giữ

- Kết nối mang danh tính đã xác thực. Một phòng tuần tự hóa lệnh và kiểm quyền ghi bằng `owner_epoch` khi chốt. Gói luật tạo quyết định theo phiên bản. Tách dữ liệu công khai và riêng kể cả khi nối lại, đổi chủ hay phát lại.
- Một nhóm phòng giúp đăng ký đúng danh mục trong cùng ứng dụng. Ví dụ Mật Hội có thể chứa nhóm Gián Điệp và Nối Từ. Lọc tên gói không tạo ranh giới an toàn. Chỉ bổ sung không gian ứng dụng khi có yêu cầu cách ly quyền, cấu hình, sự kiện và dữ liệu. Vùng triển khai hạ tầng là một khái niệm khác.
- Dịch vụ ví tùy chọn ở mức triển khai. Khi đã cấp ví, người chơi đổi trò vẫn giữ một ví theo mã người dùng. Khách và ván chơi vui không sinh bút toán. Sảnh web công khai chưa nối ví. Tiền là số nguyên, lệnh dùng UUIDv7 ổn định và [ghi ý định trước khi gọi ví](decisions/0006-journal-before-wallet.md). Nhãn hiển thị không cấp quyền giao dịch.
- [Khung trò nhóm](decisions/0073-social-game-engine.md) đã áp dụng một phần. Mẫu theo lượt chạy được độc lập với vai ẩn. Chỉ tách thêm dịch vụ hoặc thử ngôn ngữ khác sau khi đo cùng kịch bản.

Xem [lộ trình và phép thử](../tasks/NHIP-ENGINE.md) và [tên thương hiệu](decisions/0077-nhip-engine.md).
