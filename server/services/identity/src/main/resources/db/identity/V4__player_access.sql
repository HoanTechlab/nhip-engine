-- Tên đăng nhập và user_id vẫn thuộc identity_account. Chỉ tài khoản đăng nhập
-- bằng nhà cung cấp, chưa đặt mật khẩu cục bộ, mới có password_hash NULL.
ALTER TABLE identity_account DROP CONSTRAINT identity_login_method,
    ALTER COLUMN password_hash DROP NOT NULL,
    ADD COLUMN recovery_hash bytea,
    ADD CONSTRAINT identity_login_method CHECK (
        (login_method='OTP' AND nickname IS NULL AND password_hash IS NOT NULL AND recovery_hash IS NULL)
        OR (login_method IN ('PASSWORD','FEDERATED') AND nickname IS NOT NULL
            AND char_length(nickname) BETWEEN 1 AND 16
            AND ((login_method='PASSWORD') = (password_hash IS NOT NULL)))
    );
ALTER TABLE identity_session ADD COLUMN verified_until_ms bigint NOT NULL DEFAULT 0;
CREATE INDEX identity_session_user_active ON identity_session(user_id, expires_ms) WHERE NOT revoked;

CREATE TABLE identity_provider (
    provider text NOT NULL CHECK (provider IN ('google','facebook')),
    client_id text NOT NULL,
    subject text NOT NULL CHECK (char_length(subject) BETWEEN 1 AND 255),
    user_id bigint NOT NULL REFERENCES identity_account(user_id),
    linked_ms bigint NOT NULL,
    PRIMARY KEY (provider, client_id, subject),
    UNIQUE (user_id, provider)
);

-- subject NULL trước khi đổi mã. Sau xác minh, thay phiếu mới, bỏ state và ràng buộc với cookie mới.
CREATE TABLE identity_oauth (
    browser_hash bytea PRIMARY KEY,
    state_hash bytea,
    provider text NOT NULL CHECK (provider IN ('google','facebook')),
    client_id text NOT NULL,
    link_session uuid REFERENCES identity_session(session_id) ON DELETE CASCADE,
    subject text,
    expires_ms bigint NOT NULL,
    CHECK ((state_hash IS NULL) <> (subject IS NULL))
);
CREATE INDEX identity_oauth_expiry ON identity_oauth(expires_ms);
CREATE INDEX identity_oauth_link ON identity_oauth(link_session) WHERE link_session IS NOT NULL;
