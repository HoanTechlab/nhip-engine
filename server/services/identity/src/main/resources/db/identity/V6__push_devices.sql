-- id thiết bị không phải định danh người chơi. Một cài đặt chỉ gắn với một phiên.
CREATE TABLE notification_device (
    fingerprint bytea PRIMARY KEY,
    session_id uuid NOT NULL REFERENCES identity_session(session_id) ON DELETE CASCADE,
    platform text NOT NULL CHECK (platform IN ('web','android','ios')),
    subscription text NOT NULL,
    bound_ms bigint NOT NULL,
    UNIQUE (session_id,platform)
);

CREATE FUNCTION notification_unbind() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM notification_device WHERE session_id=NEW.session_id;
    RETURN NEW;
END;
$$;
CREATE TRIGGER notification_session_revoked AFTER UPDATE OF revoked ON identity_session
FOR EACH ROW WHEN (NEW.revoked AND NOT OLD.revoked) EXECUTE FUNCTION notification_unbind();

CREATE INDEX notification_waiting ON player_notification(created_ms) WHERE NOT is_read AND NOT claimed;
