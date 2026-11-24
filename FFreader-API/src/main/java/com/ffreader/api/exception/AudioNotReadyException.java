package com.ffreader.api.exception;

/** The audio asked for doesn't exist yet, or there is no text to make it from. */
public class AudioNotReadyException extends RuntimeException {
    public AudioNotReadyException(String message) {
        super(message);
    }
}
