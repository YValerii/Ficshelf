-- The reader's own score for a story, 1 to 10; 0 until they rate it.
ALTER TABLE fanfics ADD COLUMN my_rating SMALLINT NOT NULL DEFAULT 0;

ALTER TABLE fanfics ADD CONSTRAINT chk_fanfics_my_rating CHECK (my_rating BETWEEN 0 AND 10);
