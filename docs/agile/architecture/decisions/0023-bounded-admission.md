# ADR-0023. Giới hạn tiếp nhận lệnh phòng và ví

Ngày 14/12/2026. Bổ sung 0006, 0008, 0009. Không đổi định dạng nhật ký hay trạng thái giao dịch.

## Bối cảnh

Ví chậm có thể làm đầy bộ nhớ trước khi khoá ván. Huỷ hoặc chốt bị kẹt sẽ kéo dài thời gian giữ tiền.

## Quyết định

Giới hạn đầu vào theo làn ví và từng phòng. Làn giữ một hàng đợi theo thứ tự đến, dành chỗ trống
cho chốt, huỷ và bù. Không đưa lệnh đến sau lên trước. Phòng giới hạn lệnh bên ngoài, danh sách đợi
một biên nhận và số vé mỗi ván. Phản hồi nội bộ và phục hồi đi qua cùng hộp thư, không tranh suất nhận mới.

Ví trả `OVERLOADED` khi **lần gửi này** chưa vào hàng. Nó không nói lần gửi trước có hiệu lực hay không.
Sau khi giao lệnh mà mất phản hồi vẫn dùng `OUTCOME_UNKNOWN`. Cả hai đều phải gửi lại cùng mã và nội dung
với khoảng chờ tăng dần. Phòng không coi quá tải là từ chối nghiệp vụ. Tại cổng dùng `RATE_LIMITED` khi đầy.

## Kiểm và quay lui

Giữ khoá ghi, lấp đầy hàng và gửi huỷ sau giữ. Kiểm không vượt trần, không đảo lệnh, số dư và sổ kép
khớp sau khi xả. Bên đọc cũ gặp trạng thái mới phải giữ lệnh chưa rõ. Triển khai bên đọc trước bên ghi.
Có thể quay lui mã khi hàng đã xả, không cần thay đổi dữ liệu.
