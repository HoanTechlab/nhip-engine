-- Fence a deliberate placement change while holding the same row lock as claims and appends.
CREATE FUNCTION bzn_move_room(p_room bigint, p_seen_epoch bigint, p_target text, p_standby text) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    placement room_placement%ROWTYPE;
    new_epoch bigint;
BEGIN
    PERFORM 1 FROM room_head WHERE room_id = p_room FOR UPDATE;
    SELECT * INTO placement FROM room_placement WHERE room_id = p_room;
    IF NOT FOUND OR placement.placement_epoch <> p_seen_epoch
       OR p_target IS NULL OR p_target = '' OR p_standby IS NULL OR p_standby = '' OR p_target = p_standby
       OR NOT EXISTS (SELECT 1 FROM node_lease WHERE cell = p_target AND expires_at > clock_timestamp()) THEN
        RETURN NULL;
    END IF;
    IF placement.active_cell = p_target AND placement.preferred_cell = p_target
       AND placement.standby_cell = p_standby THEN
        RETURN placement.placement_epoch;
    END IF;
    IF placement.active_cell IS DISTINCT FROM p_target THEN
        UPDATE room_head
           SET owner_node = NULL, owner_epoch = owner_epoch + 1, updated_at = clock_timestamp()
         WHERE room_id = p_room;
    END IF;
    UPDATE room_placement
       SET preferred_cell = p_target, standby_cell = p_standby, active_cell = p_target,
           placement_epoch = placement_epoch + 1
     WHERE room_id = p_room
    RETURNING placement_epoch INTO new_epoch;
    RETURN new_epoch;
END
$$;
