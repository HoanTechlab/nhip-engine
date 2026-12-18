# Kiến trúc game nhóm theo lượt và giai đoạn

**Đề xuất ngày 19/12/2026** · Đối chiếu mã tại `2b9b800` · [Quyết định 0073](decisions/0073-social-game-engine.md) · [Kế hoạch tách và nghiệm thu](../tasks/SOCIAL-GAME-EXTRACTION.md)

[Kiến trúc](#2-kiến-trúc-đích) · [Hiện trạng](#3-đánh-giá-mã-đang-chạy) · [Vòng đời phòng](#4-người-chơi-đi-qua-phòng-như-thế-nào) · [So sánh ba trò](#5-khả-năng-nào-dùng-chung-khả-năng-nào-thuộc-game) · [Vai ẩn](#6-bài-kiểm-tra-khó-nhất-cho-khung-dùng-chung) · [Thư viện luật](#7-hợp-đồng-mở-rộng-và-cách-viết-game-tiếp-theo) · [Giao diện](#8-giao-diện-dùng-chung-và-giao-thức) · [Vận hành](#9-dữ-liệu-phiên-bản-và-vận-hành)

## 1. Tóm tắt cho người quyết định

**Đầu tư vào trải nghiệm chơi cùng một nhóm bạn.** Cả ba game đều cần một nhóm người vào đúng phòng, chọn ghế, xác nhận, bắt đầu, nhận đúng thông tin của mình và chơi tiếp. Chúng khác nhau rõ nhất ở thời điểm hành động, thông tin phải giấu và cách phân định kết quả.

Đề xuất một **sub-engine** (khung nghiệp vụ dùng chung cho một nhóm game) gồm thư viện luật thuần trên máy chủ và khung phòng trên trình duyệt. Lõi hiện có vẫn chịu trách nhiệm về phiên, phân quyền kỹ thuật, lưu trữ, đồng hồ và khôi phục. Trò mới cần cung cấp thông số phòng, luật, dữ liệu và vùng thao tác của riêng nó. Mục tiêu kiểm chứng là thêm được game theo lượt đơn giản mà không sửa dịch vụ phòng, câu lệnh cơ sở dữ liệu, mã Gián Điệp hay giao diện phòng dùng chung.

**Thứ tự đầu tư** bắt đầu từ tài khoản sảnh chung theo [quyết định 0074](decisions/0074-player-account.md). Sau đó đến khung phòng và giao diện, bộ xử lý lượt, chia vai và hành động bí mật nhiều người. Dùng một tình huống Nối Từ rất nhỏ và một đêm Ma Sói giả lập để kiểm chứng sớm. Chưa cần làm hai trò hoàn chỉnh. Mọi mô tả về hai trò này dưới đây là kịch bản thiết kế đề xuất.

### Ba quyết định sản phẩm có tác động đến kiến trúc

| Quyết định | Lý do | Điều giữ được về sau |
|---|---|---|
| Tách cách chơi khỏi chế độ kinh tế | Nối Từ có thể chơi vui hoặc tính hạng. Gián Điệp vừa có lượt riêng, vừa có lượt đồng thời | Một trò có nhiều cách chơi mà không phải tạo lại cả hệ thống |
| Phòng sống qua nhiều ván. Mỗi ván chốt người chơi và dữ liệu riêng | Đổi chủ, mất mạng và bị loại mang ba ý nghĩa khác nhau | Tái đấu, khách ngồi xem và trở lại đúng vai mà không chia lại bài |
| Chia sẻ cơ chế, giữ quyết định thắng thua tại game | Đếm phiếu có thể giống nhau. Cách xử lý hòa, quyền đoán từ hoặc thắng theo phe lại khác | Sửa luật một game không kéo theo thay đổi luật trò khác |

### Hai trục kế thừa từ [kế hoạch engine chung](ENGINE-GENERAL-2026-12-16.md)

- **Chế độ** quyết định xác thực, giá trị phải bảo vệ và cách kết thúc. `CASUAL` cho phép khách, điểm trong ván, hủy theo chính sách bạn bè. `RANKED` cần tài khoản, ghép trình độ, luật mùa và xử lý bỏ cuộc. `WALLET` cần kiểm quyền, giữ tiền, chốt hoặc hoàn, đối soát. Chỉ mở `CASUAL` cho khung đề xuất trong đợt này.
- **Cách chơi** là tập khả năng ghép được. Một lượt riêng, một lượt chung, một vòng thảo luận, chọn phe, phiếu, từ điển hoặc hành động kín có thể cùng xuất hiện. Thẻ thể loại để tìm trò ở sảnh không cấp quyền hoặc kích hoạt ví.
- **Ví thuộc người chơi.** Sảnh, phòng và tất cả trò dùng cùng mã người chơi. Mỗi loại tiền có một số dư trên ví đó. Điểm ván không quy đổi thành tiền. Chỉ luật giao dịch thay đổi theo chế độ. Máy chủ kiểm điều kiện, ghi nhận sự chấp thuận và quyết toán trên ví chung. Chủ phòng không thể đổi điều kiện tiền trong lúc chơi.

## 2. Kiến trúc đích

```mermaid
flowchart TB
  Portal["Sảnh chung<br/>Danh tính · Danh mục · Chat sảnh"]
  Shell["Khung phòng trên web<br/>Mời · Ghế · Đồng hồ · Chat · Thoại · Lịch sử"]
  Views["Giao diện trò<br/>Thẻ từ · Mục tiêu · Ô nối từ"]
  Core["Lõi đang có<br/>Phiên · Danh mục phòng · Thành viên · Khóa ghi · Lưu trữ"]
  Host["Điều phối ván chơi vui<br/>HostedRooms · MatchClock · MatchLoop"]
  Pack["Thư viện nghiệp vụ nhóm<br/>Lượt · Phân bổ · Quyền · Sẵn sàng · Phiếu"]
  Logic["Luật từng trò<br/>Nội dung · Giai đoạn · Kết quả"]
  Econ["Bàn và ván có tiền<br/>TableRules · RoundRules · InstantRules"]
  Player["Tài khoản nền tảng · user_id"]
  Wallet["Ví người chơi · user_id và loại tiền<br/>Số dư · Khoản giữ · Sổ giao dịch"]
  Portal -->|"Đăng nhập"| Player
  Player -->|"Sở hữu"| Wallet
  Player -->|"Cùng mã người chơi"| Core
  Portal --> Shell
  Shell --- Views
  Shell <-->|"Giao thức phòng và lệnh trò"| Core
  Core --> Host
  Host -->|"Gọi luật đã đăng ký"| Logic
  Logic -->|"Chọn thành phần cần dùng"| Pack
  Core --> Econ
  Econ -->|"Lệnh giữ, chốt hoặc hoàn đã kiểm quyền"| Wallet
```

Ví dụ, người chơi có 137 VIN trước khi vào Gián Điệp. Sau khi đổi phòng, chơi xong và mở trò khác, người đó vẫn có 137 VIN nếu không có giao dịch nào khác. Với bàn cần giữ 20 VIN, dịch vụ ví ghi nhận 117 VIN khả dụng và 20 VIN đang giữ. Đổi màn hình không làm mất khoản giữ. Hủy hợp lệ và hoàn đủ sẽ đưa số khả dụng về 137 VIN.

| Hợp phần | Sở hữu và bảo đảm | Không được phụ thuộc vào |
|---|---|---|
| Sảnh chung và danh mục | Danh tính, phiên khách, trò được mở, chế độ, số người, đường vào, kênh chat sảnh | Dữ liệu vai hoặc điều kiện thắng |
| Ví của người chơi | Số dư theo loại tiền, lệnh giữ, quyết toán, hoàn và đối soát theo người chơi | Tên trò, biệt danh, ghế hay phòng làm khóa sở hữu |
| Lõi phòng và tiến trình xử lý | Danh mục phòng, khóa, phiên thành viên, ghế, quyền quản lý, thời gian, giao dịch, biên nhận, ghi ảnh, kiểm soát gửi | Các tên như Gián điệp, Sói, Mr. White |
| `bzn-social`, thư viện Java đề xuất | Hàm thuần cho danh sách theo thứ tự, phân bổ không trùng, quyền theo giai đoạn, đủ xác nhận, đếm phiếu | Cơ sở dữ liệu, mạng, ví, đồng hồ hệ điều hành, trạng thái dùng chung có thể ghi |
| Gói luật từng trò | Chọn các hàm trên, luật hợp lệ, nội dung, thứ tự giải quyết, kết quả và dữ liệu riêng | Dịch vụ phòng, truy vấn trực tiếp, đăng tin trực tiếp |
| `@bzn/social-room`, khung web đề xuất | Một vòng đời vào và rời, bố cục, quyền thao tác, trò chuyện, thoại, nhắc lượt, chuyển giai đoạn và phát lại | Mã thông điệp nội bộ, tên giai đoạn hoặc bộ chọn giao diện của Gián Điệp |
| Phần web của trò | Giải mã nội dung riêng, bàn chơi, hành động đặc thù và diễn giải kết quả | Tự mở thêm kết nối, tự nhận quyền, tự đếm giờ chốt ván |

**Giới hạn triển khai.** Giữ cùng tiến trình phòng, một giao dịch cho một thay đổi ván và một đồng hồ điều khiển trò. Không phát sinh giao tiếp mạng giữa các thư viện. Mỗi game vẫn là một `GameModule` nạp qua `ServiceLoader`. Lõi chỉ biết hợp đồng `StateRules` và các phần mở rộng thực sự cần. Thư viện nhóm phụ thuộc vào hợp đồng đó. Gói luật phụ thuộc vào thư viện nhóm. Lõi không nhập lớp của trò.

## 3. Đánh giá mã đang chạy

Phân biệt phần đã có, phần giao diện còn gắn với Gián Điệp và năng lực còn thiếu. Các liên kết dưới đây trỏ đến mã để kiểm chứng.

| Hạng mục | Hiện trạng quan sát được | Vị trí và hành động đề xuất |
|---|---|---|
| Tài khoản, phiên, kết nối | [WebIdentity][identity], [Connection][connection] và [AppShell][app] đã có nền tảng. [main.ts][main] tự lấy phiên khách, dựng kết nối và tiếp tục phòng | Sảnh giữ phiên, khung dùng một kết nối được cấp. Giữ khả năng đi thẳng từ liên kết mời |
| Danh mục và tạo phòng | [directory.ts][directory] lọc `spy`. [main.ts][main] mặc định 6100 và 16 phòng, chọn điểm đầu ngẫu nhiên, gọi tạo lần lượt. [Cấu hình triển khai][deploy] cũng gán dải. [Web hub][hub] gắn đường dẫn cụ thể | Lõi cấp phòng theo gói và chế độ. Bỏ kiến thức dải số khỏi trình duyệt. Kết xuất danh mục và đường dẫn từ một bản kê phát hành |
| Công khai, riêng tư, vé, ghế, chủ, vắng mặt | [V23][v23] lưu nhóm, phiên tham gia và quyền, [V29][v29] xử lý hạn bắt đầu. [HostedRoom][net] có các lệnh. [main.ts][main] còn tự chọn ghế và thử lại | Giữ quyền và khóa trong lõi. Khung phòng dùng cùng quy trình vào, ngồi, xem, mời, đổi chủ và xử lý lỗi |
| Chốt ván, điểm, khôi phục | [HostedRooms][host] chốt danh sách, kiểm mã gói và phiên bản, tạo dữ liệu đầu ván, xử lý lệnh và điểm. [V26][v26] phân biệt dừng và chơi lại | Tái sử dụng nguyên vòng đời. Bổ sung cấu hình có phiên bản và kiểm điều kiện đồng nhất trước khi mở |
| Lượt và hạn | [StateRules][rules] có `Timed`. [MatchClock][clock] hỗ trợ lượt cá nhân và lượt chung, chống lệnh cùng người bị đảo thứ tự. [MatchLoop][loop] xử lý hết giờ | Giữ lịch trong lõi. Thư viện tính người kế tiếp, nhóm được trả lời và điều kiện sang bước. Trò chọn bước và hậu quả hết giờ |
| Danh sách, vai và nội dung | [SpyRules.begin][spy] chọn cặp từ, chia gián điệp và Mr. White không lặp, xoay người mở lượt. [SpyModule][module] có 18 cặp từ | Tách thuật toán phân bổ, xác nhận đủ số lượng và thứ tự. Giữ tỷ lệ vai, cặp từ, thông tin mỗi người được biết ở trò |
| Vai, đội và thông tin riêng | [StateRules][rules] có `PlayerView`, `TeamRoster`. [TeamChat][team] chốt đội trong ván, có thể trả danh sách đồng đội | Tách **phe thắng**, **người biết nhau** và **kênh được dùng**. Không gán mọi Dân cùng một đội chat để mô phỏng phe bí mật |
| Phiếu và xác nhận | [SpyRules][spy] xử lý sẵn sàng thảo luận, đổi hoặc hủy phiếu, tính hòa và loại. [V26][v26] xử lý dừng và chơi lại | Chỉ tách phép tính phiếu trong trò. Tách rõ bốn loại quyết định ở mục 5 |
| Chat phòng và đội | [V23][v23] kiểm vai `PLAYER` khi gửi chat phòng. [ManagedChat][chat] và [TeamChat][team] đã có kiểm duyệt và lịch sử. Chat phòng chưa hỏi luật người gửi còn sống hay đang ban đêm | Lõi vẫn kiểm quyền thành viên và kiểm duyệt. Thêm điểm kiểm quyền ở máy chủ cho từng kênh, cả gửi, nhận, lấy lịch sử và thu hồi |
| Gọi thoại | [RoomVoice][voice] kết hợp ghế hợp lệ và danh sách `speakers`, tối đa 12 ghế. [Thư viện thoại][voiceclient] đã có vòng đời cuộc gọi. [Điều khiển][voiceui] còn nằm ở trò | Chia sẻ các nút. Tách quyền nghe, nói và nhóm nhận nếu thật sự cần. Đóng thoại khi phương thức hiện tại chưa bảo đảm bí mật |
| Dữ liệu công khai, riêng, lịch sử | [HostedRooms.snapshot][host] trả `public_state`, `personal_state`, `turn_player`, phiên bản, danh sách thoại. [MatchReplay][replay] đọc khung công khai, giới hạn người tham gia | Giữ cơ chế lọc, kiểm thêm các dấu hiệu gián tiếp ở mục 6 trước khi mở hành động kín |
| Giao diện và nhắc lượt | [table.ts][table] ghép danh sách, quản trị và bàn chơi. [chat.ts][chatui] tìm nút `#ready-to-vote`, [phase.ts][phase] biết từng giai đoạn, [reminder.ts][remind] dùng khóa riêng của trò | Tách khung, nhận hành động có kiểu và thông tin hiển thị. Giữ nhắc cá nhân theo lựa chọn, không rung cả phòng |
| Phát hành | [RoomCatalog][catalog] đối chiếu gói. [RulePackage][package] kiểm nguồn chứa lớp đăng ký. Đây chưa phải mã băm của toàn bộ thư viện phụ thuộc | Chốt cả phiên bản thư viện nghiệp vụ và dữ liệu tĩnh trước khi dùng chung ở nhiều trò |

**Chi phí cần tránh.** Hiện một lần tìm chỗ tạo nhóm có thể chạm đủ 16 phòng đã cấu hình, sau đó còn bước chọn ghế. Tăng số trò và phòng bằng cách nhân dải số trên máy khách sẽ tăng số lượt qua mạng lúc sảnh đông. Ngược lại, thêm một dịch vụ điều phối riêng chỉ để đếm phiếu sẽ tạo thêm nơi giữ trạng thái. Hai vấn đề này cần hai cách xử lý khác nhau.

## 4. Người chơi đi qua phòng như thế nào

### Phân biệt các danh tính và vòng đời

| Đối tượng | Phạm vi | Ví dụ cần phân biệt |
|---|---|---|
| Tài khoản và phiên thiết bị | `user_id` và từng kết nối | Hai thẻ cùng người vẫn chỉ có một ghế, một quyền chọn. Mất mạng ngắn chưa phải rời phòng |
| Phòng được cấp sẵn | `room_id` gắn với gói luật và cấu hình phục vụ | Mã 6108 có thể được dùng lại cho nhiều nhóm theo thời gian |
| Nhóm đang sử dụng phòng | `room_id + group_id` | Nhóm mới không lấy chat, lời mời, nháp hoặc quyền chủ của nhóm trước |
| Lần tham gia | `membership_id` gắn với người và phòng | Rời rồi vào lại có mã mới. Sự kiện rời đến chậm không được đá phiên mới |
| Chủ nhóm | `host_id` trên phòng | Có quyền điều hành. Không đồng nghĩa người tham gia ván, người có lượt hoặc người có thể xem toàn bộ vai |
| Ghế chờ | Vị trí, người ngồi và trạng thái xác nhận | Người vào xem không chiếm ghế. Thứ tự ghế có thể được giữ khi đổi chủ |
| Người tham gia | `room_id + match_no + user_id` | Chốt theo ghế ở đầu ván. Bị loại hoặc rời tạm không được tự thay bằng người khác |
| Vai, phe, trạng thái sống, kênh, lượt | Theo ván, có thể thay đổi theo giai đoạn | Mr. White vừa bị loại vẫn được đoán. Sói có thể biết nhau trong khi người cùng phe Dân không biết nhau |
| Quyền ghi của tiến trình | Chủ ghi, thế hệ và hạn thuê của nút | Máy chủ chuyển quyền ghi khi phục hồi độc lập với chuyển chủ phòng 45 giây |

```mermaid
stateDiagram-v2
    state "Phòng trống" as Trong
    state "Đang chờ" as Cho
    state "Chờ chủ bắt đầu" as SanSang
    state "Đang chơi" as DangChoi
    [*] --> Trong
    Trong --> Cho: Tạo nhóm, cấp chủ
    Cho --> SanSang: Đủ ghế và xác nhận
    SanSang --> Cho: Hủy hoặc thiếu điều kiện
    SanSang --> SanSang: Hết 45 giây, đổi chủ nếu còn đủ điều kiện
    SanSang --> DangChoi: Chốt danh sách và mở ván mới
    DangChoi --> DangChoi: Đồng thuận chơi lại, thay mã ván
    DangChoi --> Cho: Kết thúc, dừng hoặc bỏ hoang
    Cho --> Trong: Thành viên cuối cùng rời phòng
```

Sơ đồ mô tả nhóm Gián Điệp. Đồng hồ sẵn sàng do chính sách phòng bật. Khách quan sát đến hoặc rời, gửi lại xác nhận và nối lại không làm mới hạn. Khi cả phòng đồng thuận dừng thì bỏ kết quả. Khi kết thúc tự nhiên mới tính điểm. Trở về chờ thì xác nhận lại. Ván thay thế do biểu quyết dùng đúng danh sách đã chốt và phân vai mới ngay.

### Luồng tạo nhóm và vào ghế đề xuất

1. **Tìm phòng.** Sảnh đọc danh mục theo `module_id`, chế độ, phiên bản và trạng thái. Hiện số người thực ngồi, khả năng vào chơi hoặc xem. Máy chủ lọc phòng riêng trước khi phân trang. Tên trò trên thanh địa chỉ chỉ phục vụ điều hướng.
2. **Tạo nhóm.** Ứng dụng gửi `CreateGroup(requestId, moduleId, mode, profileId, visibility, nickname)`. Máy chủ xác thực, kiểm hạn mức, chọn phòng trống đúng gói đã cấp, còn chủ ghi và đang nhận người. Tránh quét toàn bộ danh sách từ máy khách. Chọn có giới hạn và bỏ qua hàng đang bị khóa. Phân biệt bận tạm thời và thực sự hết phòng.
3. **Chốt.** Dưới khóa theo thứ tự của lõi, kiểm lại điều kiện, tạo nhóm, chủ, tư cách thành viên và ghế đầu tiên cùng một giao dịch. Ghi biên nhận theo tài khoản, mã yêu cầu và dấu vân tay nội dung. Gửi trùng trả đúng kết quả còn hiệu lực. Cùng mã nhưng đổi tham số thì từ chối. Khi nhóm cũ đã đóng, trả kết quả hết hiệu lực thay vì cấp nhóm khác.
4. **Đăng ký nhận tin.** Sau khi ghi thành công, tiếp tục quy trình `ROOM_JOIN` rồi `VIEW` có sẵn. Cổng kiểm đúng tư cách thành viên. Nếu mất phản hồi hoặc đổi cổng, truy lại biên nhận và vào đúng nhóm. Không tin mã thành viên do người dùng khai. Tài khoản không quay lại vẫn chịu hạn vắng mặt.
5. **Vào nhóm có sẵn.** Chia rõ ý định `PLAY`, `WATCH` và `RESUME`. Vé gắn nhóm, đối tượng nếu có và quyền người được mời. Nhập mã không thay vé riêng. Vé mời chơi chỉ dùng khi cấp được quyền đã hứa. Nếu ghế cuối bị lấy, giao dịch lấy ghế thất bại không làm mất vé. Đề nghị vào xem riêng khi được phép. Người mới trong ván không được thêm vào danh sách đang chơi.
6. **Bắt đầu.** Kiểm lại dưới khóa số ghế hợp lệ, cấu hình, danh sách xác nhận, quyền chủ và hạn. Ghi cùng lúc người tham gia có thứ tự, mã gói, cấu hình ván, kết quả phân bổ, ảnh chung đầu tiên và hạn lượt. Sau khi ghi, mỗi ứng dụng chỉ đọc phần được cấp cho mình.

Đây là hợp đồng mới đề xuất. Cần giữ được `CREATE/ENTER/ACCEPT` cũ khi chạy song song. Không đổi cách cấp phòng có tiền. Nếu nhiều cụm cùng phục vụ, định tuyến yêu cầu tạo tới một nơi có thẩm quyền theo mã yêu cầu trước khi thử lại. Phân bổ phòng trong một cụm trước, chưa cần giao dịch xuyên cụm.

**Sang game khác cùng nhóm.** Hiện gói luật gắn với phòng. Chơi tiếp Gián Điệp dùng lại nhóm, mở ván mới. Muốn cả nhóm chuyển sang Nối Từ, nên cấp phòng đích và cho từng người xác nhận theo lời mời. Không tráo luật của phòng đang bận. Chỉ bổ sung danh tính nhóm bạn độc lập với phòng khi thực sự triển khai nhu cầu di chuyển cả nhóm.

## 5. Khả năng nào dùng chung, khả năng nào thuộc game

| Khả năng | Gián Điệp hiện tại | Ma Sói giả lập | Nối Từ giả lập | Quyết định |
|---|---|---|---|---|
| Vào, xem, mời, ghế, chat chờ | 3–12 ghế, chủ chỉ bấm bắt đầu | Ghế đủ cho bộ vai được chọn | Có thể chơi từ hai người | Dùng khung chung. Phạm vi số người và loại vé theo cấu hình |
| Chia người | Xoay vị trí đầu, bốc vai không trùng | Bộ vai được kiểm số lượng, có vai duy nhất | Theo thứ tự ghế hoặc xoay người mở | Tách danh sách và phép chọn không lặp. Chỉ bật chia vai khi cần |
| Giai đoạn | Mô tả, thảo luận, bầu, bầu phụ, đoán | Đêm, giải quyết, công bố, thảo luận, bỏ phiếu | Lượt một người, đổi người, nối tiếp | Dùng chung thứ tự và đồng hồ. Đồ thị chuyển giai đoạn do trò sở hữu |
| Thông tin | Từ riêng, phiếu của mình, cơ cấu vai công khai | Vai riêng, một số người biết nhau, kết quả soi riêng | Từ trước và người tới lượt công khai | Tách dữ liệu được nhìn theo người. Không bắt mọi trò phải có phần riêng |
| Xác nhận và bầu | Sẵn sàng bầu, sửa và hủy phiếu đến hạn | Có thể bầu công khai ban ngày và chọn kín ban đêm | Không cần phiếu trong luật | Hai thành phần tùy chọn cho xác nhận và phiếu. Hành động bí mật có yêu cầu bổ sung |
| Kênh giao tiếp | Thoại theo danh sách đang chơi, khán giả chỉ đọc chat phòng | Tắt thoại chung ban đêm, kênh Sói riêng nếu đã đủ bảo đảm | Tùy chọn tắt gợi ý khi đang nhập từ | Chính sách theo giai đoạn. Quyết định nghe, nói, đọc, gửi độc lập |
| Nội dung | Chọn cặp từ, chống nói lộ từ | Khả năng của từng vai, thứ tự hóa giải | Đơn vị nối, kiểm từ điển, dấu tiếng Việt và từ bị dùng lại | Gói nội dung có phiên bản. Không dùng chung bộ so sánh từ khi ngữ nghĩa khác |
| Kết thúc | Thắng theo phe, Mr. White thắng riêng hoặc hòa | Giải quyết đồng thời rồi kiểm điều kiện theo phe | Hết lượt hợp lệ, số mạng hoặc điểm | Trò tính kết quả. Lõi chốt đúng một lần, lưu lịch sử theo quyền |

### Chia người qua ba bước độc lập

1. **Chốt người thật.** Lõi tạo danh sách theo ghế đã xác nhận. Kiểm trùng bằng mã tài khoản, không dùng tên hiển thị. Tư cách quan sát và danh sách thiết bị không thêm người chơi.
2. **Xếp lượt.** Giữ thứ tự, xoay người xuất phát hoặc xáo trộn theo yêu cầu trò. Danh sách gốc bất biến. Người đã bị loại rời danh sách tới lượt thông thường nhưng vẫn có thể có quyền đặc biệt.
3. **Phân vai tùy chọn.** Trò tính số vai, giới hạn, các cặp không tương thích và dữ liệu riêng. Thư viện kiểm tổng, chọn không lặp từ nguồn ngẫu nhiên do máy chủ cấp và lưu kết quả ngay khi mở. Không suy ra vai từ thứ tự lượt. Nối lại chỉ đọc kết quả. Nếu bộ vai không hợp lệ, hủy toàn bộ thao tác bắt đầu, trả lý do đủ để sửa phòng.

Ví dụ với Gián Điệp, giữ phép tính 3–6 người có 1 gián điệp, 7–9 có 2, 10–12 có 3. Từ 6 người thêm một Mr. White. Bàn 6 người có 4 Dân, 1 Gián điệp và 1 Mr. White. Cùng thuật toán chọn không lặp có thể dùng cho Ma Sói, còn ngưỡng này thuộc riêng Gián Điệp. Với Nối Từ chỉ cần hai bước đầu.

### Bốn thao tác trông giống nhau trên giao diện

| Thao tác | Ai quyết định | Hạn và kết quả |
|---|---|---|
| Sẵn sàng ở phòng chờ | Các ghế ngoài chủ, với cấu hình hiện tại | Đủ điều kiện mở hạn 45 giây cho chủ. Hết hạn đổi chủ. Chủ rời phòng theo quy tắc riêng của [0062](decisions/0062-hosted-rooms.md), còn hết hạn bắt đầu chỉ chọn ghế khác sẵn sàng theo [0072](decisions/0072-host-start-clock.md) |
| Sẵn sàng chuyển sang bầu | Người còn hoạt động trong giai đoạn thảo luận | Đủ người hoặc hết 45 giây thì mở bầu. Không thay chủ |
| Phiếu loại trong ván | Người có quyền bầu theo luật | Gián Điệp cho sửa, rút, tự chốt sau 25 giây hoặc 15 giây ở lượt phụ. Đủ phiếu vẫn chờ hạn. Luật xử lý hòa |
| Dừng hoặc chơi lại | Thành viên thi đấu hợp lệ theo [0068](decisions/0068-vote-active-roster.md) | Dừng cần những người trong danh sách còn tham gia đồng ý. Chơi lại cần đủ danh sách. Phản đối hoặc hết 30 giây không hủy ván. Quyền này độc lập với quyền bầu loại |

Người bị loại nhưng còn là thành viên trong danh sách đầu ván có thể vẫn có phiếu quản lý. Dùng chung danh sách còn sống cho cả bốn thao tác sẽ làm sai quyền. Trong ván, chủ chỉ được hẹn mời ra. Lịch này theo sang ván thay thế và được thực hiện khi nhóm kết thúc chuỗi chơi lại.

## 6. Bài kiểm tra khó nhất cho khung dùng chung

### Đêm Ma Sói có thể lộ vai dù lá bài được giấu

Chọn một biến thể để kiểm kiến trúc. Ban đêm Sói chọn mục tiêu, Bảo vệ chọn người bảo vệ và Tiên tri chọn người soi. Cả ba cùng một hạn công khai. Ban ngày mọi người còn sống thảo luận. Khán giả chỉ đọc phần công khai. Trình tự giải quyết và luật thắng thuộc biến thể.

[RoomMatch][proto] hiện đưa `turn_player` ra phòng. Nếu mở một lượt riêng cho Tiên tri, mọi người biết ngay ai là Tiên tri. Nếu mở lượt chung rồi ghi từng lựa chọn như lệnh thường, [bzn_match_update][v23] tăng phiên bản và mốc thay đổi phòng, [RoomMaintenance][maintenance] phát sự kiện, [V25][v25] có thể ghi thêm khung. [Ảnh phòng][host] còn chứa danh sách thoại, đồng đội và hạn vắng mặt của từng người cho chủ. Chỉ giấu nội dung trong `personal_state` chưa giải quyết được các dấu hiệu ấy.

| Người nhận | Có thể thấy trong đêm giả lập | Lệnh được phép trong trò | Giao tiếp đề xuất |
|---|---|---|---|
| Dân còn sống, kể cả chủ | Đang là đêm và hạn chung | Không có lệnh đêm | Đọc thông tin chung, tạm khóa gửi và thoại |
| Sói còn sống | Như Dân và thông tin đồng bọn được luật cấp | Chọn mục tiêu trong danh sách hợp lệ | Ban đầu chỉ chọn kín. Chỉ mở chat Sói sau khi tách quyền động |
| Tiên tri | Như Dân và lựa chọn của mình. Nhận kết quả riêng khi giải quyết xong | Soi một người | Không nhận kênh Sói |
| Bảo vệ | Như Dân và lựa chọn của mình | Bảo vệ một người theo luật | Không nhận lựa chọn của Sói hoặc kết quả soi |
| Người bị loại | Thông tin đã được công khai | Không có lệnh đêm trong biến thể này | Không nhắn hoặc nói vào nhóm đang chơi |
| Khán giả | Thông tin công khai cho người xem | Không có | Chỉ đọc phần công khai |

**Hai lớp xử lý theo nhu cầu.** Với bầu Gián Điệp, số người nộp phiếu là công khai có chủ ý. Dùng `Timed.revisable` và [V27][v27] như hiện tại. Với đêm Ma Sói, ngay cả số hành động đã nộp cũng phải kín. Đề xuất thêm cơ chế nhận lựa chọn riêng, chỉ kích hoạt với giai đoạn khai báo kín.

```mermaid
sequenceDiagram
    participant P as Người có vai
    participant E as Lõi phòng
    participant S as Kho lựa chọn kín
    participant G as Luật của trò
    participant O as Người xem
    E->>O: Đêm, số lượt và hạn chung
    E->>P: Cùng thông tin chung và phần riêng được phép
    P->>E: Chọn mục tiêu, mã lệnh, lượt, phiên bản lựa chọn riêng
    E->>G: Kiểm hành động và mục tiêu
    G-->>E: Cho phép
    E->>S: Ghi lựa chọn và biên nhận riêng trong giao dịch
    E-->>P: Xác nhận riêng sau khi ghi
    Note over E,O: Không phát thay đổi phòng cho từng lựa chọn
    E->>S: Đến hạn, khóa và đọc lựa chọn cuối hợp lệ
    E->>G: Giải quyết đồng thời với quy tắc của trò
    G-->>E: Trạng thái kế và phần được công bố
    E->>O: Bình minh và kết quả chung
    E->>P: Kết quả riêng được cấp sau khi ghi
```

#### Hợp đồng của lựa chọn kín, đề xuất cho giai đoạn sau

- Giai đoạn chung có `turn_player = 0`, số lượt tăng đều, một hạn do máy chủ đặt. Danh sách người có thể thao tác và mục tiêu được tính riêng. Chờ đến hạn dù mọi người đã chọn hoặc vai đặc biệt không còn. Không tạo một chuỗi thời gian ngắn dài tùy theo vai còn sống.
- Vị trí ghi được định danh bằng phòng, ván, lượt, người và loại hành động. Mã lệnh nhận diện lần gửi, phiên bản riêng nhận diện lần sửa. Cùng mã và nội dung trả biên nhận cũ khi còn quyền. Cùng mã khác nội dung bị từ chối. Hai thiết bị gửi lệnh khác nhau dựa trên cùng bản cũ thì chỉ một thay đổi thắng.
- Lõi giữ quyền ghi duy nhất. Lưu lựa chọn kín bền trong cùng kho phòng, khóa theo thứ tự cũ, kiểm thành viên, phiên bản gói, thế hệ chủ ghi và hạn thực thi. Không chạy đường ghi công khai cho từng lựa chọn. Giữ phiên bản công khai ổn định, chỉ trả phiên bản riêng cho chính người đó. Không làm lộ thời điểm qua hạn vắng mặt của người khác, thông báo hệ thống, biến động danh sách thoại hay số khung phát lại.
- Đến hạn, tác vụ của `MatchLoop` đọc tập lựa chọn dưới khóa ván, gọi hàm xử lý kín thay cho `timeout(state)` đơn giản của giai đoạn này. Trò xử lý người bỏ lượt, xung đột và hiệu ứng đồng thời theo thứ tự cố định độc lập thứ tự gói tin đến. Ghi trạng thái, hạn kế, kết quả công khai và đánh dấu kết thúc lượt kín cùng giao dịch. Sau lỗi chỉ có hai khả năng, chưa giải quyết hoặc đã giải quyết trọn vẹn.
- Người trở lại lấy đúng lựa chọn của mình. Nếu một người rời, luật quyết định giữ hay bỏ lựa chọn hợp lệ đã gửi. Ván hủy hoặc thay thế làm vô hiệu lựa chọn cũ. Xóa nội dung tạm sau khi chốt. Chỉ giữ biên nhận tối thiểu theo thời hạn chống trùng, không ghi đối tượng bị chọn vào nhật ký vận hành.
- Cần mở rộng giao thức cho biên nhận riêng và khai báo khả năng tương thích. Máy khách cũ không hiểu lượt kín thì không được vào chơi cấu hình ấy. Không dùng biên nhận công khai hiện tại để suy ra số lựa chọn của người khác.

**Phép thử đối chiếu.** Chạy hai ván với cùng dữ liệu công khai và cùng mốc thời gian. Một ván không có lựa chọn đêm, ván kia có nhiều lượt chọn rồi sửa. Trước bình minh, so sánh dữ liệu và chuỗi thông báo tới Dân, chủ phòng không có vai và người xem, bao gồm ảnh đọc lại sau nối mạng, số khung, số phiên bản, hạn, trạng thái thoại và lỗi trả về. Sau khi bỏ các mã vận chuyển ngẫu nhiên, những gì họ quan sát được qua giao thức phải giống nhau. Phép thử không cam kết che mọi dấu vết thời gian ở tầng mạng.

### Chính sách chat và thoại

Máy chủ lấy giao của quyền tài khoản, lần tham gia, chính sách phòng, trạng thái ván và giới hạn kênh. Quyền chủ chỉ bổ sung thao tác quản lý. Khi thiếu dữ liệu xác định quyền kín thì từ chối. Giao diện chỉ thể hiện quyết định đã được cấp.

- Chat chung, chat phe và chat người bị loại có tập đọc, viết, xem lịch sử và thu hồi riêng. Thay đổi vai không cấp lịch sử cũ mặc định. Kiểm cả người nhận khi phát, không chỉ kiểm người gửi lúc ghi. Định danh nhóm người nhận và thế hệ quyền để chặn dữ liệu đến muộn từ giai đoạn cũ.
- `TeamRoster` hiện dùng cho đội cố định biết nhau. Không tái sử dụng nguyên danh sách đồng đội để đại diện cho phe thắng bí mật. Đợt đầu Ma Sói giả lập khóa toàn bộ trao đổi đêm, chỉ cấp thao tác riêng. Kênh phe động là hạng mục phụ thuộc riêng.
- Giữ hành vi thoại tự nguyện, tắt mic và tắt nghe độc lập, không tự bật lại mic khi đổi giai đoạn. Với thoại qua máy chủ, phải kiểm quyền gửi, nhận và thế hệ cuộc gọi trên luồng thực tế. Với kết nối trực tiếp giữa trình duyệt, chặn báo hiệu mới không bảo đảm luồng cũ đã dừng. Chỉ mở chế độ bí mật sau khi kiểm chứng khả năng ngắt và lọc tại điểm kiểm soát được. Nếu không đạt, tắt thoại trong toàn ván có yêu cầu bảo mật đó.
- Giới hạn thoại 12 ghế hiện tại là điều kiện hạ tầng. Nếu game cần nhiều ghế hơn, cho chạy cấu hình không thoại hoặc đánh giá hạ tầng âm thanh riêng. [Quyết định 0070](decisions/0070-room-voice-socket.md) ghi rõ giới hạn định tuyến khi dùng nhiều nút.

## 7. Hợp đồng mở rộng và cách viết game tiếp theo

### Chỉ đưa vào thư viện những phép tính có ý nghĩa ổn định

Các tên bên dưới minh họa giao diện dự kiến. Không phải API đã phát hành.

| Thành phần | Đầu vào → đầu ra | Trò còn phải quyết định |
|---|---|---|
| `Roster`, danh sách | Ghế chốt, thứ tự, tập đủ điều kiện → người tiếp hoặc không còn ai | Có bỏ lượt, mất mạng, hồi sinh hay kết thúc |
| `Assignment`, phân bổ | Danh sách, số lượng đã kiểm, nguồn ngẫu nhiên → ánh xạ không trùng | Tỷ lệ vai, điều kiện ghép, ai biết ai |
| `Readiness`, xác nhận giai đoạn | Tập cần xác nhận, tập đã xác nhận → tiến độ và điều kiện đủ | Có cho chuyển sớm, có cho rút, xử lý người rời |
| `Ballot`, phiếu | Tập bầu, mục tiêu, lựa chọn cuối → số phiếu, nhóm dẫn đầu và trường hợp không phiếu | Tự bầu, công bố, xử hòa, bầu phụ và hậu quả |
| `Audience`, quyền theo đối tượng | Trạng thái ván, người nhận và kênh → tập thao tác và thông tin có thể xem | Những gì vai này được biết tại giai đoạn này |
| `Turn` và `Timed` hiện có | Số lượt, người hoặc lượt chung, khoảng thời gian → hạn được lưu bởi lõi | Chuyển bước, hình phạt và cách mở lượt sau |

Lựa chọn đầu tiên là giữ `SpyRules` làm lớp nối với `StateRules`. Tách từng hàm thuần, tiếp tục dùng dữ liệu lưu của Gián Điệp. Không tạo một lớp cha với hàng loạt hàm bắt buộc như chia vai, bầu, loại, hồi sinh cho mọi game. Không nhập số hiệu lệnh của một game vào giao thức phòng. Các lớp nối chỉ công bố các khả năng thực sự hỗ trợ.

### Một trò mới cần khai báo những gì

Ví dụ dưới đây là cấu hình công khai đề xuất cho Gián Điệp. Cấu trúc này chưa có trong giao thức. Máy chủ sinh dữ liệu công khai từ gói luật và cấu hình phòng đã kiểm tra. Việc giới hạn người mới vào giữa ván ở chế độ chỉ xem cần được thực thi cả trên máy chủ. Hiện [V23][v23] có thể nhận thành viên chưa có ghế với tư cách `PLAYER` dù họ không thuộc danh sách thi đấu.

```text
Trò                 spy
Chế độ              CASUAL
Ghế chơi            3 đến 12
Quyền vào           công khai hoặc riêng theo vé, cho phép quan sát
Vào khi đang chơi   người mới chỉ xem, người cũ trở lại đúng tư cách
Xác nhận            ghế ngoài chủ, đủ điều kiện thì chủ có 45 giây
Hết hạn bắt đầu     chọn ngẫu nhiên ghế khác đã sẵn sàng
Điều khiển          lượt cá nhân và lượt chung có hạn
Thành phần          thứ tự, phân vai, xác nhận, phiếu, thẻ riêng
Truyền thông        chat phòng, thoại theo nhóm được phép
Kết quả             điểm trong ván, lịch sử và phát lại theo quyền
```

Đổi sang Nối Từ chỉ chọn thành phần thứ tự và lượt cá nhân. Cấu hình không có phân vai thì máy chủ không tạo dữ liệu vai, ứng dụng không tải thẻ bí mật, không có màn hình chờ chia vai. Cùng một bộ điều khiển phòng vẫn xử lý chủ, ghế và quan sát.

**Tách mặc định khỏi tùy chỉnh.** Hiện [V29][v29] ghi trực tiếp khoảng 45 giây ở nơi tính hạn và trong thông báo, còn [giao diện][table] có mốc ba người. Bước đầu giữ hành vi ấy. Khi có trò cần hạn khác, đọc cùng một cấu hình đã chốt để tính hạn, mô tả điều kiện và tạo thông báo. Nếu số người tối thiểu của bộ vai lớn hơn sức chứa, từ chối cấu hình từ lúc đăng ký thay vì để phòng mắc kẹt ở trạng thái chờ.

**Cách quyết định một yêu cầu mới nên đặt ở đâu.** Nếu sai sót có thể cấp quyền, ghi hai lần hoặc làm lệch dữ liệu của nhiều loại phòng, đưa ràng buộc vào lõi. Nếu hai trò cần cùng phép tính với cùng quy tắc kiểm đúng sai, đưa vào thư viện nhóm. Nếu phần giống nhau chỉ là cách hiển thị, tách thành phần giao diện. Nếu thay đổi làm đảo kết quả của riêng một trò, ưu tiên để trong luật trò đó đến khi có bằng chứng dùng chung.

### Ba ví dụ kiểm tra tính tổng quát

- **Gián Điệp.** `Mô tả → Thảo luận → Bầu → Bầu phụ nếu hòa → Xử lý loại`. Mr. White được đoán nếu bị loại. Nếu chưa phân thắng thua, xoay người mở vòng. Tách xếp lượt, đủ xác nhận và đếm phiếu. Trò giữ luật cấm lộ từ, cơ cấu vai, giới hạn vòng và kết quả. Trước và sau tách, cùng đầu vào và cùng chuỗi ngẫu nhiên phải cho cùng góc nhìn ở mọi bước.
- **Nối Từ.** `Chọn từ đầu → Lượt cá nhân → Kiểm tra → Đổi lượt hoặc kết thúc`. Dùng ví dụ nối theo tiếng cuối, `học sinh → sinh nhật`. Danh sách người chơi và đồng hồ là đủ. Từ sai có thể cho nhập lại trong hạn cũ. Khi từ bị từ chối, không ghi chuyển lượt và không cấp lại thời gian. Từ đúng là lệnh của trò, không lấy tin nhắn chat làm nước đi. Chốt phiên bản từ điển, quy tắc dấu, từ ghép và giới hạn chuỗi. Không dùng phép bỏ dấu của Gián Điệp để hợp nhất `ma` và `má`. Không gọi dịch vụ từ điển qua mạng khi đang giữ khóa ván.
- **Ma Sói.** `Phân vai → Đêm kín → Giải quyết → Bình minh → Thảo luận → Bầu → Kiểm tra thắng`. Một vòng có nhiều lượt máy chủ. Dùng cùng cơ chế phân bổ và đếm phiếu, thêm nhận lựa chọn kín. Luật quy định thứ tự bảo vệ, tấn công, soi, người đồng thời mất quyền và khi nào công bố. Không dùng quy tắc thắng của Gián Điệp.

Nếu sau này có đố vui đồng thời, thử ghép lượt chung trả lời một lần với điểm từng câu. Nếu là game hành động liên tục, tiếp tục dùng `StateRules.Realtime`. Không chuyển mô phỏng liên tục sang đồng hồ lượt.

## 8. Giao diện dùng chung và giao thức

### Trách nhiệm theo màn hình

| Vùng | Khung dùng chung | Phần trò cung cấp |
|---|---|---|
| Trang chủ | Danh tính, danh mục trò, chat sảnh, điều hướng liên kết mời | Tên, mô tả, ảnh, nhãn thể loại, số người |
| Sảnh trò | Danh sách phòng, chọn chơi hoặc xem, tạo nhóm, điều kiện còn ghế | Lựa chọn bộ từ, bộ vai hoặc luật phụ đã được máy chủ cho phép |
| Phòng chờ | Mã, quyền riêng tư, mời, chủ, ghế, xác nhận, đồng hồ, chat và thoại | Bản giải thích điều kiện bắt đầu, cấu hình đã chốt |
| Trong ván | Tên giai đoạn, thời gian, danh sách, quyền quản lý, thông báo, kênh chat và điều khiển thoại | Bàn chơi, thẻ bí mật, ô nhập, lựa chọn mục tiêu hoặc phiếu |
| Kết thúc và lịch sử | Chơi tiếp, rời phòng, bảng điểm, thời gian, trạng thái hủy, điều khiển phát lại | Diễn giải thắng thua và cách vẽ một khung công khai theo phiên bản |

Dùng lại [thiết kế sảnh chung](../tasks/GAME-HUB-LOBBY.md) và [quy tắc trải nghiệm đã thử](../tasks/SPY-ROUND-UX.md). Giữ phong cách Material, nền, vị trí chat và thoại quen thuộc. Trên màn hình hẹp, khi mở chat vẫn thấy hạn và thao tác đúng lúc. Khi đóng chat, đưa tiêu điểm về hành động phù hợp. Ẩn thông tin bí mật lúc rời màn hoặc đổi phiên. Không lưu vai hay từ bí mật trong bộ nhớ lâu dài của trình duyệt.

**Hợp đồng trình bày.** Máy chủ trả dữ liệu công khai, dữ liệu cá nhân đã lọc, danh sách quyền của chính người đó và hạn. Mã trình bày của từng game chuyển thành dữ liệu sau cho khung. Khung không cần biết `Phase.GUESS` hay tìm nút trong cây giao diện của game.

```text
Màn hình = thông tin phòng + phần công khai + phần của tôi
Thanh lượt = nhãn giai đoạn + thời điểm hết hạn + hành động chính nếu có
Hành động = mã ổn định + nhãn + khả năng thực hiện + nơi trở về sau khi đóng chat
Kênh = định danh theo phạm vi + quyền đọc, gửi, nghe, nói + thế hệ quyền
Nhắc cá nhân = định danh ván, lượt, người nhận và loại nhắc
```

- Tách nút sẵn sàng và phiếu thành thành phần hiển thị tùy chọn. Nút trong chat và nút trên bàn gọi cùng một hàm gửi lệnh. Chỉ rung khi đến lượt cá nhân và người đó đã bật nhắc. Không phát lại khi vừa đồng bộ, chuyển thiết bị hoặc xem lịch sử.
- [Thư viện mạng][net] sở hữu mã lệnh, kết nối, mã mời và yêu cầu. Tái sử dụng vòng đời đăng ký trong [game-sdk][sdk] và [app-shell][app] qua bộ nối. Một thiết bị chỉ có một nơi giữ phiên, một luồng đọc phòng và một bộ điều khiển thoại cho phòng đang mở. Kết nối lại thì đọc ảnh mới, kiểm `membership_id`, bỏ dữ liệu phiên cũ, không tự xác nhận còn hoạt động.
- Tách mã phòng khỏi đường dẫn. Ứng dụng cũ vẫn mở được liên kết đúng trò. Khóa vé tiếp tục nằm trong phần sau dấu `#` và được xóa khi đọc. Chỉ nạp giao diện trò từ danh mục đã được đóng gói, không thực thi địa chỉ tùy ý lấy từ lời mời.
- Mọi lệnh đều được máy chủ kiểm lại. Nút bị ẩn chỉ giúp tránh thao tác sai. Nếu ảnh đã cũ, lấy lại ảnh và quyền mới. Khi mất phản hồi, tra lệnh cũ trước khi cho gửi lại. Không dùng nội dung lỗi để tiết lộ dữ liệu riêng của người khác.

### Những thay đổi giao thức thực sự cần

| Thời điểm | Hợp đồng đề xuất | Tương thích |
|---|---|---|
| Bóc giao diện đầu tiên | Tiếp tục `LobbyRoom`, `RoomView`, `RoomMatch` và lệnh có sẵn. Dùng bộ nối cho luật 5 | Đổi cấu trúc mã, giữ nguyên dữ liệu truyền |
| Cấp phòng trên máy chủ | Thêm yêu cầu tạo nhóm, trả mã phòng và kết quả đã ghi. Bổ sung cấu hình công khai theo trò và chế độ | Máy cũ dùng đường cũ trong thời gian chuyển. Ứng dụng mới chỉ thử đường cũ khi chắc chắn máy chủ không hỗ trợ và chưa nhận lệnh tạo |
| Quyền theo giai đoạn | Bổ sung quyền của chính người xem, phiên bản cấu hình, mốc thay đổi quyền và định danh lần mở nhóm an toàn để đối chiếu | Trường thiếu không được hiểu thành cấp quyền kín. Kiểm phiên bản máy khách khi vào |
| Hành động kín | Biên nhận và phiên bản lựa chọn chỉ cho người nhận, kết quả chung khi hết hạn | Tách khỏi số phiên bản công khai. Không bật trên cấu hình cũ |

## 9. Dữ liệu, phiên bản và vận hành

### Những gì cần chốt

- **Theo gói phát hành.** Mã trò ổn định, phiên bản luật, phiên bản giao thức tối thiểu, khả năng dùng chung, dấu kiểm tra mã luật, thư viện nghiệp vụ và nội dung tĩnh. Nguồn chính sách hợp lệ do máy chủ nắm. Bản kê web cung cấp giao diện tương thích, không có quyền nới giới hạn.
- **Theo nhóm.** Lưu cấu hình phòng đã chuẩn hóa và phiên bản cấu hình. Giới hạn ghế thực tế không vượt sức chứa đã cấp. Kiểm tổ hợp nhỏ nhất, lớn nhất, số vai và tính khả dụng của thoại trước khi công bố. Khi cho sửa cấu hình ảnh hưởng ván, chỉ sửa lúc chờ, tăng phiên bản và hủy các xác nhận cùng hạn cũ. Nếu cấu hình sửa sát lệnh bắt đầu, chỉ một thao tác được chấp nhận trên phiên bản đã thấy.
- **Theo ván.** Giữ danh sách, chế độ, phiên bản cấu hình và nội dung, kết quả ngẫu nhiên, trạng thái riêng, ảnh chung, lượt và hạn. Khi bốc từ, ghi từ đã chọn. Khi tra từ điển, chốt đúng phiên bản từ điển bất biến cho toàn ván. Không đọc cấu hình mới nhất để diễn giải lại ván cũ.
- **Theo lệnh.** Duy trì mã lệnh, dấu kiểm tra nội dung và phản hồi. Tách dữ liệu thao tác kín khỏi sự kiện công khai. Kiểm cả thời điểm hết hạn dưới khóa. Chỉ công bố sau giao dịch thành công.
- **Theo lịch sử.** Theo [0063](decisions/0063-ranked-team-replay.md), chỉ người dự ván hợp lệ được xem lại khi còn hạn. Khung phát lại ghi phần công khai theo từng thời điểm, không đưa vai đã lật cuối ván ngược về khung đầu. Không phát lại thao tác ghi ví, tin nhắn, âm thanh hoặc lựa chọn riêng. Ván dừng, bị thay thế hoặc bỏ hoang không có bản phát lại bình thường.

**Điểm cần sửa trước khi tách thư viện Java.** [RulePackage][package] hiện kiểm nguồn chứa lớp đăng ký, còn [RoomCatalog][catalog] kiểm gói và [PackageUpgrade][upgrade] nâng theo phiên bản. Nếu chỉ thêm một thư viện Java bên cạnh gói trò, thay thư viện có thể đổi hành vi mà mã kiểm tra gói trò vẫn y nguyên. Đề xuất bản kê bất biến chứa mã băm từng phụ thuộc nghiệp vụ và nội dung, được đóng trong chính gói trò. Lúc khởi động phải đối chiếu với tệp thật và từ chối phục vụ khi sai. Khi thư viện đổi, đóng gói lại và tăng phiên bản luật của các trò bị ảnh hưởng. Hai phiên bản không tương thích chạy ở các nhóm tiến trình khác nhau trong lúc chuyển. Không thay tệp đang được dùng bởi ván mở.

### Kiểm soát sức tải trước khi mở rộng

| Nút thắt | Thử và đo | Hành động nếu vượt ngân sách |
|---|---|---|
| Nhiều người tạo phòng cùng lúc | Số yêu cầu qua mạng cho mỗi nhóm, tranh khóa, thời gian tạo, hết phòng, nhóm bị tạo trùng | Chỉ mục phòng trống theo gói và chế độ, chọn có giới hạn, phân vùng theo nhóm phòng |
| Cả phòng cùng bầu rồi đọc lại | Lần đọc mỗi phiên bản, kích thước ảnh, số byte gửi tới khách xem, độ trễ từ ghi đến nhìn thấy | Gộp cập nhật và chia sẻ phần công khai theo ván, phiên bản. Phần cá nhân phải lọc lại đúng người và lần tham gia |
| Hàng loạt phòng cùng hết giờ | Sai lệch từ hạn đến ghi, hàng chờ, tranh khóa và đổi nút | Tối ưu quét theo chỉ mục, cách ly phòng chậm. Không giãn luật chơi để che quá tải |
| Trạng thái ngày càng dài | [HostedRooms][host] hiện giới hạn 32 KiB trạng thái riêng, 16 KiB phần công khai và 63 KiB cho ảnh trả về. Đo ở kích thước lớn nhất và khi đọc ba ván | Chỉ giữ thông tin cần cho lượt hiện tại, giới hạn độ dài hoặc phân trang dữ liệu cũ. Không nhét cả từ điển hay toàn bộ chat vào ván |
| Thoại và người xem | Đo riêng phiên tắt thoại, bật thoại, bật cùng lúc và mất mạng. Phân biệt kết nối, tài khoản, ghế, phòng, luồng và tỷ lệ truyền | Bảo vệ lệnh lượt và điều khiển cuộc gọi. Tách hạ tầng truyền tiếng khi đủ bằng chứng. Không suy ra sức tải thoại từ số người gửi lệnh |

Tách thử nghiệm của nhóm phòng chơi vui và nhóm phòng tài chính. Có thể chia cụm triển khai, hàng chờ và ngân sách tài nguyên mà vẫn dùng cùng mã lõi. Kiểm đường tài chính giữ nguyên mã giao dịch, quyền ghi, khoản giữ và đối soát. Không cho một đợt tải chat hoặc âm thanh làm mất khả năng quyết toán.

**Mốc đánh giá.** [Bài 128 phòng và 1.024 người](../sprints/ENGINE-MULTIROOM-2026-12-16.md) là đối chứng lịch sử. [Cấu hình cụm Game][deploy] đang khai báo 16 phòng và giới hạn 512 kết nối tại một cổng. Hai môi trường khác nhau. Cần đo lại trên cụm thử tách biệt, giữ cùng cấu hình và cùng tải trước và sau khi tách. Không dùng số đo cũ để công bố sức tải thương mại.

## 10. Tiêu chí kết thúc đợt tách

Một người phát triển có thể thêm trò theo lượt đơn giản bằng gói luật, gói giao diện, cấu hình danh mục và dữ liệu. Tạo, mời, ghế, đồng hồ chủ, chat, thoại, thu hồi quyền và quay lại sử dụng cùng khung với Gián Điệp. Các thành phần dùng chung không kiểm tra tên trò. Trò không có vai ẩn không cần biết tới phiếu hoặc kho lựa chọn kín. Mở Ma Sói là một cổng nghiệm thu riêng.

Đọc [kế hoạch triển khai và các phép thử bắt buộc](../tasks/SOCIAL-GAME-EXTRACTION.md) trước khi bắt đầu thay đổi mã.

[identity]: ../../../client/packages/net/src/web-identity.ts
[connection]: ../../../client/packages/net/src/connection.ts
[app]: ../../../client/packages/app-shell/src/index.ts
[sdk]: ../../../client/packages/game-sdk/src/index.ts
[net]: ../../../client/packages/net/src/hosted-room.ts
[main]: ../../../client/packages/spy/src/main.ts
[directory]: ../../../client/packages/spy/src/directory.ts
[table]: ../../../client/packages/spy/src/table.ts
[phase]: ../../../client/packages/spy/src/phase.ts
[remind]: ../../../client/packages/spy/src/reminder.ts
[chatui]: ../../../client/packages/spy/src/chat.ts
[voiceui]: ../../../client/packages/spy/src/voice.ts
[voiceclient]: ../../../client/packages/voice/src/index.ts
[deploy]: ../../../deploy/game-hub/service.sh
[hub]: ../../../deploy/game-hub/games.conf.in
[rules]: ../../../server/engine/bzn-archetypes/src/main/java/bzn/cluster/room/StateRules.java
[spy]: ../../../server/games/spy/src/main/java/bzn/games/spy/SpyRules.java
[module]: ../../../server/games/spy/src/main/java/bzn/games/spy/SpyModule.java
[host]: ../../../server/services/cell/src/main/java/bzn/cell/HostedRooms.java
[clock]: ../../../server/services/cell/src/main/java/bzn/cell/MatchClock.java
[loop]: ../../../server/services/cell/src/main/java/bzn/cell/MatchLoop.java
[maintenance]: ../../../server/services/cell/src/main/java/bzn/cell/RoomMaintenance.java
[voice]: ../../../server/services/cell/src/main/java/bzn/cell/RoomVoice.java
[chat]: ../../../server/services/cell/src/main/java/bzn/cell/ManagedChat.java
[team]: ../../../server/services/cell/src/main/java/bzn/cell/TeamChat.java
[replay]: ../../../server/services/cell/src/main/java/bzn/cell/MatchReplay.java
[catalog]: ../../../server/services/cell/src/main/java/bzn/cell/RoomCatalog.java
[package]: ../../../server/services/cell/src/main/java/bzn/cell/RulePackage.java
[upgrade]: ../../../server/services/cell/src/main/java/bzn/cell/PackageUpgrade.java
[proto]: ../../../protocol/proto/bzn/client/v1alpha1/system.proto
[v23]: ../../../server/engine/bzn-journal/src/main/resources/db/journal/V23__hosted_rooms.sql
[v25]: ../../../server/engine/bzn-journal/src/main/resources/db/journal/V25__match_clock.sql
[v26]: ../../../server/engine/bzn-journal/src/main/resources/db/journal/V26__hosted_vote_active_roster.sql
[v27]: ../../../server/engine/bzn-journal/src/main/resources/db/journal/V27__revisable_turn.sql
[v29]: ../../../server/engine/bzn-journal/src/main/resources/db/journal/V29__host_start_clock.sql
