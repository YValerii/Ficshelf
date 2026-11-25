package com.ffreader.api.domain;

/** Kinds of background work recorded in the job history. */
public enum JobType {
    /** A new story's first load. */
    LOAD,
    /** Loading only missing chapters: new ones, or ones that failed before. */
    UPDATE,
    /** Loading the whole story again from scratch. */
    RELOAD,
    /** Asking the site whether one story has new chapters. */
    CHECK,
    /** Checking every loaded story for new chapters, by request or on schedule. */
    CHECK_ALL,
    /** Reloading only a story's details. */
    REFRESH_INFO,
    TRANSLATE,
    NARRATE,
    DELETE,
    /** Retrying every failed job at once. */
    RETRY_FAILED
}
