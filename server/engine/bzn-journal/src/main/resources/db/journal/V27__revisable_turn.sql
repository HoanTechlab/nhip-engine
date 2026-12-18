-- Kiểm tra một người đã sửa câu trả lời sau phiên bản họ gửi lên hay chưa.
CREATE INDEX hosted_action_version ON hosted_action(room_id,match_no,user_id,version);
