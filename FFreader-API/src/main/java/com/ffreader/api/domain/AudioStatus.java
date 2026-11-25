package com.ffreader.api.domain;

public enum AudioStatus {
    /** Waiting for a free worker, or for the story's own job to finish. */
    PENDING,
    GENERATING,
    /** Every chapter of its text has audio. */
    READY,
    /** Some chapters have audio; others failed. */
    READY_PARTIALLY,
    FAILED,
    /** Stopped on request. Chapters narrated until then stay playable; narrating again continues from there. */
    CANCELLED
}
