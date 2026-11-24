-- Library-wide defaults, edited in the UI. One row; without it the values in application.yml apply.
CREATE TABLE app_settings
(
    id                  INTEGER PRIMARY KEY,
    translate_languages VARCHAR(512) NOT NULL,
    narrate             BOOLEAN      NOT NULL,
    updated_at          TIMESTAMPTZ
);

-- A newly added story gets the defaults once its first load has chapters. Existing stories don't.
ALTER TABLE fanfics
    ADD COLUMN defaults_pending BOOLEAN NOT NULL DEFAULT FALSE;

-- A new translation is narrated once it finishes, if the defaults said so when it was requested.
ALTER TABLE translations
    ADD COLUMN narrate_when_done BOOLEAN NOT NULL DEFAULT FALSE;

-- Where the reader stopped in each edition: "original" or a translation's language.
CREATE TABLE reading_positions
(
    id               UUID PRIMARY KEY,
    fanfic_id        UUID             NOT NULL REFERENCES fanfics (id) ON DELETE CASCADE,
    source           VARCHAR(16)      NOT NULL,
    chapter_number   INTEGER          NOT NULL,
    paragraph        INTEGER          NOT NULL,
    -- Through the whole edition, 0 to 1, for showing on the story's card.
    progress         DOUBLE PRECISION NOT NULL,
    updated_at       TIMESTAMPTZ      NOT NULL,
    CONSTRAINT uq_reading_position UNIQUE (fanfic_id, source)
);

CREATE INDEX idx_reading_positions_fanfic_id ON reading_positions (fanfic_id);
