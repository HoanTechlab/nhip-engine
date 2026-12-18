-- Cùng một user_id cho sảnh, ván và ví. Tài khoản đã có tiếp tục yêu cầu OTP.
ALTER TABLE identity_account
    ADD COLUMN login_method text NOT NULL DEFAULT 'OTP',
    ADD COLUMN nickname text,
    ADD COLUMN failed_logins int NOT NULL DEFAULT 0,
    ADD COLUMN failure_window_ms bigint NOT NULL DEFAULT 0,
    ADD CONSTRAINT identity_login_method CHECK (
        (login_method='OTP' AND nickname IS NULL)
        OR (login_method='PASSWORD' AND nickname IS NOT NULL AND char_length(nickname) BETWEEN 1 AND 16)
    );
