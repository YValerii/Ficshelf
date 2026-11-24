-- Update checks: how many chapters the site reported the last time anyone looked.
ALTER TABLE fanfics ADD COLUMN remote_chapters_count INTEGER;
ALTER TABLE fanfics ADD COLUMN last_checked_at TIMESTAMPTZ;
ALTER TABLE fanfics ADD COLUMN update_check_error TEXT;

UPDATE fanfics SET remote_chapters_count = chapters_count;

-- One row per story and target language.
CREATE TABLE translations
(
    id                        UUID PRIMARY KEY,
    fanfic_id                 UUID          NOT NULL REFERENCES fanfics (id) ON DELETE CASCADE,
    language                  VARCHAR(16)   NOT NULL,
    status                    VARCHAR(32)   NOT NULL DEFAULT 'PENDING',
    title                     VARCHAR(1024),
    description               TEXT,
    chapter_label             VARCHAR(128),
    translated_chapters_count INTEGER       NOT NULL DEFAULT 0,
    error_message             TEXT,
    pdf_path                  VARCHAR(2048),
    created_at                TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at                TIMESTAMPTZ,
    CONSTRAINT uq_translation_fanfic_language UNIQUE (fanfic_id, language)
);

CREATE INDEX idx_translations_fanfic_id ON translations (fanfic_id);

-- Translated chapter text, kept so new chapters can be translated without redoing old ones.
CREATE TABLE chapter_translations
(
    id             UUID PRIMARY KEY,
    translation_id UUID    NOT NULL REFERENCES translations (id) ON DELETE CASCADE,
    chapter_number INTEGER NOT NULL,
    content        TEXT    NOT NULL,
    CONSTRAINT uq_chapter_translation UNIQUE (translation_id, chapter_number)
);

CREATE INDEX idx_chapter_translations_translation_id ON chapter_translations (translation_id);
