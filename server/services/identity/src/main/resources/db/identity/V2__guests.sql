-- Không cấp trùng mã khi chạy nhiều nút hoặc khởi động lại.
ALTER TABLE identity_account ADD CONSTRAINT registered_range CHECK(user_id < 4611686018427387904);
CREATE SEQUENCE identity_guest AS bigint MINVALUE 4611686018427387904 NO CYCLE;
