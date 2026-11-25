-- Filtering: where the story sits on the site, whether it is finished, and its pairings.
ALTER TABLE fanfics ADD COLUMN category VARCHAR(128);
ALTER TABLE fanfics ADD COLUMN fandom VARCHAR(512);
ALTER TABLE fanfics ADD COLUMN completed BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE fanfics ADD COLUMN site_updated_at TIMESTAMPTZ;
-- Pairings, "Harry P./Daphne G.|Ron W./Luna L.", derived from the bracketed groups in characters.
ALTER TABLE fanfics ADD COLUMN pairings VARCHAR(1024);

UPDATE fanfics f
SET pairings = (SELECT string_agg(regexp_replace(trim(m[1]), '\s*,\s*', '/', 'g'), '|')
                FROM regexp_matches(f.characters, '\[([^\]]+)\]', 'g') AS m)
WHERE f.characters LIKE '%[%]%';

CREATE INDEX idx_fanfics_fandom ON fanfics (fandom);
