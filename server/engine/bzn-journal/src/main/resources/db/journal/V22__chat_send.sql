-- Một lần gọi cho mỗi tin. Cùng thứ tự khóa với kiểm duyệt, không dùng chung giao dịch giữa các kênh.
CREATE FUNCTION bzn_chat_send(p_room bigint,p_user bigint,p_issued bigint,p_body text)
RETURNS TABLE (status text,id bigint) LANGUAGE plpgsql VOLATILE SET lock_timeout = '1200ms' AS $$
BEGIN
    IF NOT bzn_lock_player(p_user,p_issued) THEN
        RETURN QUERY SELECT 'DENIED',NULL::bigint;
        RETURN;
    END IF;
    PERFORM pg_advisory_xact_lock(hashtextextended('chat:' || p_room::text,0));
    IF p_room<>0 AND NOT EXISTS (
        SELECT FROM room_module m JOIN room_head h USING(room_id)
        JOIN node_lease l ON l.node_id=h.owner_node
        WHERE m.room_id=p_room AND m.accepting AND l.expires_at>clock_timestamp()
          AND NOT EXISTS (SELECT FROM room_faulted f WHERE f.room_id=m.room_id) FOR SHARE OF m
    ) THEN
        RETURN QUERY SELECT 'UNAVAILABLE',NULL::bigint;
        RETURN;
    END IF;
    IF EXISTS (SELECT FROM chat_mute WHERE room_id=p_room AND user_id=p_user AND until_at>clock_timestamp())
       OR EXISTS (SELECT FROM chat_blocked_phrase WHERE strpos(lower(p_body),lower(phrase))>0) THEN
        RETURN QUERY SELECT 'DENIED',NULL::bigint;
        RETURN;
    END IF;
    INSERT INTO lobby_chat_clock AS t(user_id,sent_at) VALUES(p_user,clock_timestamp())
        ON CONFLICT(user_id) DO UPDATE SET sent_at=excluded.sent_at
        WHERE t.sent_at<=excluded.sent_at-interval '1 second';
    IF NOT FOUND THEN
        RETURN QUERY SELECT 'LIMITED',NULL::bigint;
        RETURN;
    END IF;
    INSERT INTO chat_message(room_id,user_id,body) VALUES(p_room,p_user,p_body) RETURNING message_id INTO id;
    DELETE FROM chat_message WHERE message_id IN
        (SELECT message_id FROM chat_message WHERE room_id=p_room ORDER BY message_id DESC OFFSET 50);
    status := 'OK';
    RETURN NEXT;
END
$$;
