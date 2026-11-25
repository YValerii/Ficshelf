-- One row per background job: what ran, for which story, when, and how it ended.
-- Not tied to the story by a foreign key, so the history outlives deleted stories.
CREATE TABLE job_runs
(
    id           UUID PRIMARY KEY,
    fanfic_id    UUID,
    fanfic_title VARCHAR(512),
    type         VARCHAR(32) NOT NULL,
    -- A translation's language, or an audiobook's source ("original" or a language).
    target       VARCHAR(16),
    outcome      VARCHAR(32) NOT NULL,
    started_at   TIMESTAMPTZ NOT NULL,
    finished_at  TIMESTAMPTZ,
    -- Progress as the job's own unit: chapters, or stories for a check of the whole library.
    done_count   INTEGER,
    total_count  INTEGER,
    failed_count INTEGER,
    message      TEXT
);

CREATE INDEX idx_job_runs_started_at ON job_runs (started_at DESC);
CREATE INDEX idx_job_runs_fanfic_id ON job_runs (fanfic_id);
CREATE INDEX idx_job_runs_outcome ON job_runs (outcome);
