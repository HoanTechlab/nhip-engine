-- Vé chỉ được tiêu trong cùng giao dịch ghi thành viên, ghế và biên nhận.
-- Giữ biên nhận lâu hơn cửa sổ nhận lệnh (1 giờ + 1 phút lệch đồng hồ).
CREATE TABLE hosted_entry (
    user_id bigint NOT NULL CHECK(user_id>0),
    request_id uuid NOT NULL CHECK(uuid_extract_version(request_id)=7),
    fingerprint bytea NOT NULL CHECK(octet_length(fingerprint)=32),
    room_id bigint NOT NULL,
    group_id uuid NOT NULL,
    membership_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(user_id,request_id)
);
CREATE INDEX hosted_entry_created ON hosted_entry(created_at);
