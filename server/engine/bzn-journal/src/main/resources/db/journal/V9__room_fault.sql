-- E1 (kế hoạch engine 1.0): phòng bị cô lập vì luật hoặc bất biến của phòng phát sinh lỗi bất ngờ. Node vẫn giữ quyền
-- chủ để không node nào nhận lại rồi chạy lại đúng chỗ hỏng; bản ghi này cho giám sát báo động và cho người vận hành
-- biết lỗi nằm ở bước nào. Mỗi thế hệ chủ ghi tối đa một lần.
CREATE TABLE room_fault (
    room_id     bigint      NOT NULL REFERENCES room_head (room_id),
    owner_epoch bigint      NOT NULL CHECK (owner_epoch > 0),
    node_id     text        NOT NULL,
    stage       text        NOT NULL,
    detail      text        NOT NULL,
    faulted_at  timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (room_id, owner_epoch)
);

-- Phòng đang bị cô lập: lỗi được ghi ở đúng chủ và thế hệ hiện tại. Khi phòng được nhận lại (thế hệ mới) sau khi sửa,
-- bản ghi cũ chỉ còn là lịch sử.
CREATE VIEW room_faulted AS
SELECT f.room_id, f.owner_epoch, f.node_id, f.stage, f.detail, f.faulted_at
  FROM room_fault f
  JOIN room_head h ON h.room_id = f.room_id AND h.owner_epoch = f.owner_epoch AND h.owner_node = f.node_id;
