package com.ffreader.api.exception;

/** An unknown edition, voice or speaker. */
public class InvalidAudioRequestException extends RuntimeException {
    public InvalidAudioRequestException(String message) {
        super(message);
    }
}
