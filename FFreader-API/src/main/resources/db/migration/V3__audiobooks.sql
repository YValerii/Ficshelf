-- One audiobook per story and edition: the original text, or one of its translations.
CREATE TABLE audiobooks
(
    id                       UUID PRIMARY KEY,
    fanfic_id                UUID             NOT NULL REFERENCES fanfics (id) ON DELETE CASCADE,
    -- 'original', or the language code of the translation it reads.
    source                   VARCHAR(16)      NOT NULL,
    language                 VARCHAR(16)      NOT NULL,
    voice                    VARCHAR(128)     NOT NULL,
    speaker                  VARCHAR(64),
    status                   VARCHAR(32)      NOT NULL DEFAULT 'PENDING',
    generated_chapters_count INTEGER          NOT NULL DEFAULT 0,
    duration_seconds         DOUBLE PRECISION NOT NULL DEFAULT 0,
    error_message            TEXT,
    -- Where the listener stopped. Written only by its own query, never by the generator.
    last_chapter             INTEGER,
    last_position_seconds    DOUBLE PRECISION,
    playback_rate            DOUBLE PRECISION,
    last_listened_at         TIMESTAMPTZ,
    created_at               TIMESTAMPTZ      NOT NULL DEFAULT now(),
    updated_at               TIMESTAMPTZ,
    CONSTRAINT uq_audiobook_fanfic_source UNIQUE (fanfic_id, source)
);

CREATE INDEX idx_audiobooks_fanfic_id ON audiobooks (fanfic_id);

-- One MP3 file per chapter, so chapters stream and seek on their own and new ones add on.
CREATE TABLE audio_chapters
(
    id               UUID PRIMARY KEY,
    audiobook_id     UUID             NOT NULL REFERENCES audiobooks (id) ON DELETE CASCADE,
    chapter_number   INTEGER          NOT NULL,
    title            VARCHAR(1024),
    file_path        VARCHAR(2048)    NOT NULL,
    duration_seconds DOUBLE PRECISION NOT NULL,
    size_bytes       BIGINT           NOT NULL,
    CONSTRAINT uq_audio_chapter UNIQUE (audiobook_id, chapter_number)
);

CREATE INDEX idx_audio_chapters_audiobook_id ON audio_chapters (audiobook_id);
