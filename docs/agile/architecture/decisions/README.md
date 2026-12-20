# Bản ghi quyết định kiến trúc (ADR)

Nguồn: kế hoạch bản 2.1 (`docs/project/GAME_ENGINE_PLAN_V2_2026-11-29.md` trong repo `game-vin-full`), việc P0-03.
Mỗi ADR gồm bối cảnh, quyết định, hệ quả, cách kiểm. ADR "Đề xuất" sẽ được chốt hoặc đổi ở cổng P0 (P0-09).

| Số | Tiêu đề | Trạng thái | File |
| --- | --- | --- | --- |
| 0001 | Java 25 LTS cho server (luồng ảo; chưa dùng Structured Concurrency) | Chấp nhận | [0001-java-25-lts-server.md](0001-java-25-lts-server.md) |
| 0002 | Netty 4.2 cho gateway (io_uring, WebSocket nhị phân, một kết nối đa game) | Chấp nhận | [0002-netty-42-gateway.md](0002-netty-42-gateway.md) |
| 0003 | Protobuf + Buf cho giao thức client và nội bộ | Chấp nhận | [0003-protobuf-buf-protocol.md](0003-protobuf-buf-protocol.md) |
| 0004 | Quyền ghi kiểm tại nơi commit (`room_head.owner_epoch`) | Chấp nhận | [0004-write-authority-at-commit.md](0004-write-authority-at-commit.md) |
| 0005 | Rào rồi mới phục hồi (fence-then-recover) khi giành phòng và phân vùng ví | Chấp nhận | [0005-fence-then-recover.md](0005-fence-then-recover.md) |
| 0006 | Ghi ý định vào journal trước khi gọi ví | Chấp nhận | [0006-journal-before-wallet.md](0006-journal-before-wallet.md) |
| 0007 | Một CSDL ví vật lý cho P1–P2, 1.024 phân vùng logic, tài khoản cộng dồn | Đề xuất – chốt ở cổng P0 | [0007-single-wallet-db-p1-p2.md](0007-single-wallet-db-p1-p2.md) |
| 0008 | Sổ cái kép và giữ tạm (hold/post/void), `cancel(transferId)` một ý nghĩa | Chấp nhận | [0008-double-entry-hold-post-void.md](0008-double-entry-hold-post-void.md) |
| 0009 | UUIDv7 cho mã ngoài và chống trùng; `tx_registry` phân vùng theo chính `tx_id` | Chấp nhận | [0009-uuidv7-ids-tx-registry.md](0009-uuidv7-ids-tx-registry.md) |
| 0010 | NATS 2.15 + JetStream chỉ để chuyển tin; nguồn sự thật là PostgreSQL | Chấp nhận | [0010-nats-transport-only.md](0010-nats-transport-only.md) |
| 0011 | Chế độ bầu DB chính theo quorum (Q1 hay Q2) | Đề xuất – chốt ở cổng P0 | [0011-primary-election-quorum-mode.md](0011-primary-election-quorum-mode.md) |
| 0012 | Ma trận phiên bản được hỗ trợ (CloudNativePG 1.30 + PostgreSQL 18.7 + Kubernetes 1.36) | Chấp nhận | [0012-supported-version-matrix.md](0012-supported-version-matrix.md) |
| 0013 | Engine client Cocos Creator 3.8.8 LTS + lõi TypeScript không phụ thuộc engine | Đề xuất – chốt trước sprint P0.3 | [0013-client-engine-cocos.md](0013-client-engine-cocos.md) |
| 0014 | Cấu trúc một kho mã (Gradle 9.9 + pnpm workspace + Buf) | Chấp nhận, tên kho theo [0077](0077-nhip-engine.md) | [0014-monorepo-structure.md](0014-monorepo-structure.md) |
| 0015 | int64 ở client là `bigint`, chuẩn hoá ở biên, không literal BigInt trong mã app | Đề xuất – chốt cùng D-V2-3 | [0015-client-int64-representation.md](0015-client-int64-representation.md) |
| 0016 | Môi trường nghiệm thu P0 trên một máy | Chấp nhận cho P0 | [0016-p0-single-host-acceptance.md](0016-p0-single-host-acceptance.md) |
| 0017 | Tạm chấp nhận kết quả P0 để triển khai P1 trên một máy | Chấp nhận cho P1 | [0017-p0-conditional-acceptance.md](0017-p0-conditional-acceptance.md) |
| 0018 | Phân công ví tự động và môi trường thử hai ô | Áp dụng cho MC-02 và lab MC-03 | [0018-dynamic-wallet-and-two-cell-lab.md](0018-dynamic-wallet-and-two-cell-lab.md) |
| 0019 | Phân công phòng theo ô và phục hồi lớp dữ liệu vùng | Áp dụng trong lab MC-03 và MC-04 | [0019-regional-placement-and-recovery.md](0019-regional-placement-and-recovery.md) |
| 0020 | Ván chung và lượt tức thời | Áp dụng trong lab P1 | [0020-round-and-instant-games.md](0020-round-and-instant-games.md) |
| 0021 | Engine nạp luật theo module | Áp dụng cho lõi, thay phần gắn game cụ thể của 0020 | [0021-engine-modules.md](0021-engine-modules.md) |
| 0022 | Phạm vi và điều kiện phát hành engine 1.0; thiết bị ảo thay thiết bị vật lý trong 0013/0015 | Định hướng triển khai, bổ sung 0021 | [0022-engine-release-boundary.md](0022-engine-release-boundary.md) |
| 0023 | Giới hạn tiếp nhận lệnh phòng và ví | Áp dụng W2 | [0023-bounded-admission.md](0023-bounded-admission.md) |
| 0024 | Mở ví cho người chơi đã xác minh | Áp dụng W1 | [0024-player-wallet.md](0024-player-wallet.md) |
| 0025 | Sảnh, thành viên phòng và chế độ bảo trì | Áp dụng thử | [0025-lobby-membership.md](0025-lobby-membership.md) |
| 0026 | Biên nhận bền khi thu gọn phòng | E3 | [0026-room-receipts.md](0026-room-receipts.md) |
| 0027 | Tách xử lý phòng và đối soát trước khi cho chơi | E4 | [0027-room-reconciliation.md](0027-room-reconciliation.md) |
| 0028 | Hạn tuyệt đối và phiên bản kết quả | E5 | [0028-round-deadlines.md](0028-round-deadlines.md) |
| 0029 | Ghim gói và nâng ở ranh giới phòng | E6 | [0029-module-binding.md](0029-module-binding.md) |
| 0030 | Thương lượng giao thức và kiểm mã lệnh | P1 | [0030-handshake.md](0030-handshake.md) |
| 0031 | Tham số lượt tức thời và biên nhận | A0 | [0031-instant-parameters.md](0031-instant-parameters.md) |
| 0032 | Thứ tự khớp vé và hoàn ván | A1 | [0032-round-matching.md](0032-round-matching.md) |
| 0033 | Danh mục chung và lịch sử sự kiện phòng | H1 | [0033-room-reports.md](0033-room-reports.md) |
| 0034 | Nguồn tiền và công bố số hũ | W7 | [0034-jackpot-tiers.md](0034-jackpot-tiers.md) |
| 0035 | Chuyển tiền giữa các phân vùng ví | W3 | [0035-wallet-transfers.md](0035-wallet-transfers.md) |
| 0036 | Ký quỹ theo lần nhận ghế và quyết toán bàn | W4 | [0036-table-escrow.md](0036-table-escrow.md) |
| 0037 | Giữ ghế theo tài khoản và vào lại từ thiết bị khác | S2 | [0037-seat-reservations.md](0037-seat-reservations.md) |
| 0038 | Bàn hai người và quyết toán theo quyết định đã ghi | A4, C4 | [0038-duel-table.md](0038-duel-table.md) |
| 0039 | Tách luật so lựa chọn của bàn và kiểm phiên bản trước quyết toán | A4, E6 | [0039-table-rules.md](0039-table-rules.md) |
| 0040 | Lịch dài, đối soát theo phần và chấm từng cửa sổ | K1 | [0040-wallet-gates.md](0040-wallet-gates.md) |
| 0041 | Phân quyền trò chuyện theo kênh | K3a | [0041-managed-chat.md](0041-managed-chat.md) |
| 0042 | Ghi nhật ký theo lô và giới hạn độc lập theo ván | K2 | [0042-room-journal-batch.md](0042-room-journal-batch.md) |
| 0043 | Tìm và giữ ghế đúng điều kiện | K3 | [0043-quick-seats.md](0043-quick-seats.md) |
| 0044 | Kiểm quyền chơi và ngừng nhận tại phòng | K4 | [0044-operations.md](0044-operations.md) |
| 0045 | Tra sổ cá nhân và phê duyệt hoàn giao dịch thử | K5 | [0045-ledger-review.md](0045-ledger-review.md) |
| 0046 | Tách xử lý bàn khi chờ ví | K6 | [0046-table-isolation.md](0046-table-isolation.md) |
| 0047 | Tra hũ theo tài khoản và mức chơi | K5, K7 | [0047-indexed-pot-lookup.md](0047-indexed-pot-lookup.md) |
| 0048 | Cách ly chờ ký quỹ và tiến trình chuyển tiền | K6 | [0048-escrow-recovery.md](0048-escrow-recovery.md) |
| 0049 | Dừng, trả quyền và mở lại phòng an toàn | K4 | [0049-room-drain-proof.md](0049-room-drain-proof.md) |
| 0050 | Dùng chỉ mục người chơi khi phân trang sổ ví | K5 | [0050-player-history-index.md](0050-player-history-index.md) |
| 0051 | Đối chiếu cơ cấu tải ví trong từng cửa sổ | K1, K7 | [0051-wallet-mix-evidence.md](0051-wallet-mix-evidence.md) |
| 0052 | Ràng buộc khoản giữ với đúng người chơi | K5 | [0052-hold-owner.md](0052-hold-owner.md) |
| 0053 | Gửi chung lệnh ví khi đã có lô lớn | K5, K7 | [0053-wallet-grouped-selects.md](0053-wallet-grouped-selects.md) |
| 0054 | Tách hàng chờ chat, ghế và danh sách phòng | K3, K3a, K6 | [0054-lobby-queue-isolation.md](0054-lobby-queue-isolation.md) |
| 0055 | Mở ván thủ công sau khi trả phòng sạch | K4 | [0055-manual-reopen.md](0055-manual-reopen.md) |
| 0056 | Đối chiếu mã thao tác với giao dịch tức thời | K5 | [0056-spin-receipts.md](0056-spin-receipts.md) |
| 0057 | Giảm số câu ghi sổ cho một lượt và dùng lại kế hoạch truy vấn | K5, K7 | [0057-wallet-write-plans.md](0057-wallet-write-plans.md) |
| 0058 | Giới hạn lượt đọc ví và gom số dư khi vào lại | K5, K6 | [0058-bounded-wallet-reads.md](0058-bounded-wallet-reads.md) |
| 0059 | Đo chi phí ghi ví theo lô và khôi phục từ nhật ký | K5, K7 | [0059-wallet-journal-experiment.md](0059-wallet-journal-experiment.md) |
| 0060 | Nhật ký thay đổi của ví và phát lại vào sổ đối chiếu | K5, K7 | [0060-wallet-effect-journal.md](0060-wallet-effect-journal.md) |
| 0061 | Chia sẻ đường nhận lệnh, giữ thứ tự từng phòng | K2, K3, K3a, K6, K7 | [0061-multi-room-ingress.md](0061-multi-room-ingress.md) |
| 0062 | Phòng do người chơi quản lý và vòng đời trận | K2, K3, K3a, K4, K5, K6 | [0062-hosted-rooms.md](0062-hosted-rooms.md) |
| 0063 | Ghép đối thủ theo trình độ, chat đội và phát lại trận | K2, K3, K3a, K4, K6, K7 | [0063-ranked-team-replay.md](0063-ranked-team-replay.md) |
| 0064 | Đồng hồ lượt và mô phỏng thời gian thực trong phòng có chủ | K2–K7 | [0064-match-clock.md](0064-match-clock.md) |
| 0065 | Quyền thoại của phòng và luồng WebRTC dùng chung | K2–K7 | [0065-room-voice.md](0065-room-voice.md) |
| 0066 | Thoại tiết kiệm băng thông, cổng chuyển tiếp và báo hiệu | K2–K7 | [0066-voice-efficiency.md](0066-voice-efficiency.md) |
| 0067 | Giới hạn kết nối, phiên và gửi tràn ở gateway | K2–K7 | [0067-gateway-connection-limits.md](0067-gateway-connection-limits.md) |
| 0068 | Biểu quyết dừng trận theo người còn thi đấu | K2–K6 | [0068-vote-active-roster.md](0068-vote-active-roster.md) |
| 0069 | Cấp quyền TURN tạm thời qua nhà cung cấp | K2–K7 | [0069-managed-turn.md](0069-managed-turn.md) |
| 0070 | Thoại qua WebSocket bảo mật cho phòng 12 người | K2–K7 | [0070-room-voice-socket.md](0070-room-voice-socket.md) |
| 0071 | Sửa phiếu trước hạn và thông báo của phòng | K2–K7 | [0071-room-ballots-notices.md](0071-room-ballots-notices.md) |
| 0072 | Hạn bắt đầu ván và đổi chủ phòng | K2–K7 | [0072-host-start-clock.md](0072-host-start-clock.md) |
| 0073 | Khung dùng chung cho game nhóm theo lượt và giai đoạn | Đề xuất | [0073-social-game-engine.md](0073-social-game-engine.md) |
| 0074 | Tài khoản và ví chung của người chơi | Áp dụng | [0074-player-account.md](0074-player-account.md) |
| 0075 | Ba cách đăng nhập, liên kết và khôi phục tài khoản | Áp dụng | [0075-player-access.md](0075-player-access.md) |
| 0076 | Hộp thư theo người chơi và kênh báo theo thiết bị | Áp dụng | [0076-notifications.md](0076-notifications.md) |
| 0077 | Tên Nhip Engine và kho riêng | Thay phần tên trong 0014. Phạm vi công bố được thay bởi 0083 | [0077-nhip-engine.md](0077-nhip-engine.md) |
| 0078 | Lộ trình và quy trình trong dự án | Phần chia nhánh được thay bởi [0082](0082-single-development-branch.md) | [0078-project-agile-workflow.md](0078-project-agile-workflow.md) |
| 0079 | Cấp phòng chơi vui và nhận ghế trong một giao dịch | Áp dụng | [0079-social-entry.md](0079-social-entry.md) |
| 0080 | Theo dõi danh mục theo trò và phạm vi ứng dụng | Áp dụng | [0080-directory-watch.md](0080-directory-watch.md) |
| 0081 | Giới hạn lượt đọc khi sảnh thay đổi liên tục | Áp dụng | [0081-directory-bursts.md](0081-directory-bursts.md) |
| 0082 | Một nhánh phát triển chung | Áp dụng | [0082-single-development-branch.md](0082-single-development-branch.md) |
| 0083 | Kho công khai và kiểm thử trên Dot | Áp dụng | [0083-public-repo-dot.md](0083-public-repo-dot.md) |
