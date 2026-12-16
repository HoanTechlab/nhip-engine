-- Trận cũ không có lịch. Không suy diễn đồng hồ từ dữ liệu thiếu.
ALTER TABLE hosted_match
    ADD COLUMN due_ms bigint,
    ADD COLUMN turn_no bigint NOT NULL DEFAULT 0,
    ADD COLUMN turn_player bigint NOT NULL DEFAULT 0,
    ADD COLUMN turn_version bigint NOT NULL DEFAULT 0,
    ADD COLUMN tick_hz int NOT NULL DEFAULT 0 CHECK(tick_hz IN (0,20,30,60)),
    ADD COLUMN tick_no bigint NOT NULL DEFAULT 0,
    ADD COLUMN input_sequences bigint[],
    ADD CONSTRAINT hosted_clock_kind CHECK(due_ms IS NULL OR
        (mode<>'WALLET' AND ((turn_no>0 AND tick_hz=0) OR
        (turn_no=0 AND tick_hz>0 AND input_sequences IS NOT NULL AND
         cardinality(input_sequences)=cardinality(players)))));
CREATE INDEX hosted_due ON hosted_match(due_ms,room_id) WHERE stage='PLAYING' AND due_ms IS NOT NULL;

-- Chỉ đánh dấu lượt nhận đồng thời. Biên nhận lệnh gửi lại vẫn lấy theo action_id.
ALTER TABLE hosted_action ADD COLUMN shared_turn bigint;
CREATE UNIQUE INDEX hosted_answer ON hosted_action(room_id,match_no,shared_turn,user_id)
    WHERE shared_turn IS NOT NULL;

CREATE OR REPLACE FUNCTION bzn_public_transition() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE teams int; idx bigint; elapsed bigint;
BEGIN
    IF TG_OP='INSERT' THEN
        SELECT team_count INTO teams FROM hosted_room WHERE room_id=NEW.room_id;
        IF NEW.mode<>'WALLET' AND teams>=2 AND cardinality(NEW.players)>=teams THEN
            INSERT INTO hosted_team(room_id,match_no,user_id,team)
                SELECT NEW.room_id,NEW.match_no,x,1+(pos-1)%teams
                 FROM unnest(NEW.players) WITH ORDINALITY AS participant(x,pos);
        END IF;
    ELSIF NEW.ended_at IS NOT NULL THEN
        DELETE FROM hosted_team_message WHERE room_id=NEW.room_id AND match_no=NEW.match_no;
        DELETE FROM hosted_team WHERE room_id=NEW.room_id AND match_no=NEW.match_no;
        IF NEW.stage<>'FINISHED' THEN
            DELETE FROM hosted_frame WHERE room_id=NEW.room_id AND match_no=NEW.match_no;
            RETURN NEW;
        END IF;
    END IF;
    IF NEW.replay_days=0 THEN RETURN NEW; END IF;
    IF NEW.mode='WALLET' THEN
        -- Không công bố lựa chọn đối thủ hoặc dữ liệu thanh toán.
        idx:=CASE NEW.stage WHEN 'PLAYING' THEN 0 WHEN 'SETTLING' THEN 1 ELSE 2 END;
    ELSIF NEW.tick_hz>0 THEN
        -- Bốn ảnh mỗi giây mô phỏng và ảnh kết thúc, kể cả khi chốt giữa hai mốc.
        -- Mỗi lần ghi tiến tối đa 4 bước ở nhịp tối thiểu 20 Hz nên không vượt qua hai mốc.
        idx:=NEW.tick_no*4/NEW.tick_hz;
        IF NEW.stage='FINISHED' THEN
            idx:=idx+1;
        ELSIF NEW.tick_no>0 AND idx=OLD.tick_no*4/NEW.tick_hz THEN
            RETURN NEW;
        END IF;
    ELSE
        idx:=NEW.version + CASE WHEN NEW.stage='FINISHED' THEN 1 ELSE 0 END;
    END IF;
    IF idx>0 THEN
        SELECT elapsed_ms INTO elapsed FROM hosted_frame
         WHERE room_id=NEW.room_id AND match_no=NEW.match_no AND frame_no=idx-1;
    ELSE
        elapsed:=0;
    END IF;
    IF idx>4096 OR elapsed IS NULL THEN
        -- Không trả bản thiếu đầu hoặc đuôi, cũng không làm hỏng trận khi quá giới hạn.
        UPDATE hosted_match SET replay_days=0,replay_until=NULL,replay_id=NULL
            WHERE room_id=NEW.room_id AND match_no=NEW.match_no;
        DELETE FROM hosted_frame WHERE room_id=NEW.room_id AND match_no=NEW.match_no;
        RETURN NEW;
    END IF;
    IF idx>0 THEN
        elapsed:=greatest(elapsed,floor(extract(epoch FROM
            (coalesce(NEW.ended_at,clock_timestamp())-NEW.started_at))*1000)::bigint);
    END IF;
    INSERT INTO hosted_frame VALUES(NEW.room_id,NEW.match_no,idx,NEW.version,elapsed,NEW.stage,NEW.public_state)
        ON CONFLICT(room_id,match_no,frame_no) DO UPDATE SET public_state=excluded.public_state WHERE excluded.frame_no=0;
    RETURN NEW;
END
$$;
