package com.ffreader.api.service;

/** Thrown at a checkpoint of a translation or narration that was asked to stop. */
public class JobCancelledException extends RuntimeException {

    public JobCancelledException() {
        super("Cancelled");
    }
}
