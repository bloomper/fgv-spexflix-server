-- A credit is a spexare in Spexregister, by id, or the name of someone outside FGV as written: one of the two. A
-- spexare's name is never stored; it is asked of Spexregister (role MEDIA) when shown, so that everyone is credited
-- by the one name Spexregister has for them.
ALTER TABLE video_credit
    MODIFY COLUMN name VARCHAR(255) NULL,
    ADD COLUMN spexare_id CHAR(36) NULL AFTER position,
    ADD INDEX idx_video_credit_spexare (spexare_id);
