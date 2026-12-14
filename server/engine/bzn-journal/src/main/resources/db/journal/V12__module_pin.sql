-- Các bản cài trước V12 không có mã xác nhận gói. Chỉ chấp nhận với phòng chưa ghim.
ALTER TABLE room_module
    ADD COLUMN package_sha256 text CHECK (package_sha256 ~ '^[a-f0-9]{64}$'),
    ADD COLUMN view_scope text NOT NULL DEFAULT 'public' CHECK (view_scope IN ('public','player')),
    ADD COLUMN binding_id uuid,
    ADD CONSTRAINT room_pin_complete CHECK ((package_sha256 IS NULL) = (binding_id IS NULL));

CREATE TABLE room_package_history (
    room_id bigint NOT NULL REFERENCES room_module(room_id),
    rules_version int NOT NULL CHECK (rules_version > 0),
    package_sha256 text NOT NULL CHECK (package_sha256 ~ '^[a-f0-9]{64}$'),
    binding_id uuid NOT NULL UNIQUE,
    at_seq bigint NOT NULL,
    registered_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (room_id, rules_version)
);

CREATE TABLE room_rule_package (
    module_id text NOT NULL,
    rules_version integer NOT NULL CHECK (rules_version > 0),
    package_sha256 text NOT NULL CHECK (package_sha256 ~ '^[a-f0-9]{64}$'),
    archetype text NOT NULL,
    view_scope text NOT NULL,
    PRIMARY KEY (module_id, rules_version)
);

ALTER FUNCTION bzn_room_fence(bigint,text,bigint) RENAME TO bzn_room_fence_owned;
CREATE FUNCTION bzn_room_fence(p_room bigint, p_node text, p_seen_epoch bigint, p_pin uuid) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    pin uuid;
BEGIN
    SELECT binding_id INTO pin FROM room_module WHERE room_id=p_room FOR SHARE;
    IF pin IS NOT NULL AND NOT EXISTS (
        SELECT FROM room_package_history h JOIN room_module m USING(room_id,rules_version,package_sha256,binding_id)
        JOIN room_rule_package p ON m.module_id=p.module_id AND m.rules_version=p.rules_version
            AND m.package_sha256=p.package_sha256 AND m.archetype=p.archetype AND m.view_scope=p.view_scope
        WHERE m.room_id=p_room AND m.binding_id=pin
    ) THEN
        RETURN NULL;
    END IF;
    IF pin IS DISTINCT FROM p_pin THEN
        RETURN NULL;
    END IF;
    RETURN bzn_room_fence_owned(p_room, p_node, p_seen_epoch);
END
$$;

CREATE FUNCTION bzn_room_fence(p_room bigint, p_node text, p_seen_epoch bigint) RETURNS bigint
LANGUAGE sql AS $$
    SELECT bzn_room_fence(p_room, p_node, p_seen_epoch, NULL::uuid);
$$;
