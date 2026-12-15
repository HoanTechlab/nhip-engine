-- Phân biệt mã đặt nhanh với đặt tay. Cùng mã chỉ có một nhóm điều kiện.
ALTER TABLE lobby_seat ADD COLUMN quick_group bytea;
CREATE INDEX quick_by_user ON lobby_seat(user_id) WHERE released_ms IS NULL AND quick_group IS NOT NULL;
CREATE INDEX room_for_group ON room_module(module_id,rules_version,room_id) WHERE accepting;
