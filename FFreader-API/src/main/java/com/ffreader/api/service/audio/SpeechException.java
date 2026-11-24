package com.ffreader.api.service.audio;

/** The speech service could not produce audio. */
public class SpeechException extends RuntimeException {

    private final boolean retryable;

    public SpeechException(String message, boolean retryable) {
        super(message);
        this.retryable = retryable;
    }

    public SpeechException(String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.retryable = retryable;
    }

    /** True for problems that may go away, such as the service starting up or being busy. */
    public boolean isRetryable() {
        return retryable;
    }
}
