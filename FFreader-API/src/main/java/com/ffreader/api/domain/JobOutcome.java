package com.ffreader.api.domain;

public enum JobOutcome {
    RUNNING,
    SUCCEEDED,
    /** Finished with only part of the work done; see the message. */
    PARTIAL,
    FAILED,
    CANCELLED,
    /** The API stopped while it ran; the work itself was resumed by a new job. */
    INTERRUPTED
}
