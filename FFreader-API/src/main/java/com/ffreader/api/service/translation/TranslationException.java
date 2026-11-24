package com.ffreader.api.service.translation;

public class TranslationException extends RuntimeException {

    /** False for errors that will not go away by trying again, such as a rejected API key. */
    private final boolean retryable;

    public TranslationException(String message, boolean retryable) {
        super(message);
        this.retryable = retryable;
    }

    public TranslationException(String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.retryable = retryable;
    }

    public boolean isRetryable() {
        return retryable;
    }
}
