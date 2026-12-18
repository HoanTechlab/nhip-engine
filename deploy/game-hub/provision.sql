BEGIN;
INSERT INTO room_seating(room_id,capacity,hold_ms)
SELECT id,12,15000 FROM generate_series(6100,6115) id ON CONFLICT(room_id) DO NOTHING;
SELECT bzn_enable_hosted(id,300) FROM generate_series(6100,6115) id
WHERE NOT EXISTS (SELECT FROM hosted_room WHERE room_id=id);
COMMIT;
