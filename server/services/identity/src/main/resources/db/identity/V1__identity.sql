CREATE TABLE identity_account (
    user_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username text NOT NULL UNIQUE,
    password_hash text NOT NULL
);

CREATE TABLE identity_challenge (
    user_id bigint PRIMARY KEY REFERENCES identity_account(user_id),
    challenge_id uuid NOT NULL UNIQUE,
    otp_digest bytea NOT NULL CHECK (octet_length(otp_digest) = 32),
    issued_ms bigint NOT NULL,
    expires_ms bigint NOT NULL CHECK (expires_ms > issued_ms),
    attempts_left integer NOT NULL CHECK (attempts_left BETWEEN 0 AND 5)
);

CREATE TABLE identity_session (
    session_id uuid PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES identity_account(user_id),
    expires_ms bigint NOT NULL,
    revoked boolean NOT NULL DEFAULT false
);

CREATE INDEX identity_session_expiry ON identity_session(expires_ms);

CREATE TABLE identity_refresh (
    token_digest bytea PRIMARY KEY CHECK (octet_length(token_digest) = 32),
    session_id uuid NOT NULL REFERENCES identity_session(session_id) ON DELETE CASCADE,
    spent boolean NOT NULL DEFAULT false
);

CREATE INDEX identity_refresh_session ON identity_refresh(session_id);
CREATE UNIQUE INDEX identity_refresh_one_current ON identity_refresh(session_id) WHERE NOT spent;
