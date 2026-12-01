-- Stories the reader marked as favorites, to find them again and list them on their own.
ALTER TABLE fanfics ADD COLUMN favorite BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX idx_fanfics_favorite ON fanfics (favorite) WHERE favorite;
