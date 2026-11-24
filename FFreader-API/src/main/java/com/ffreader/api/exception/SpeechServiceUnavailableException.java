package com.ffreader.api.exception;

/** The speech service (FFreader-TTS) is not running or failed. */
public class SpeechServiceUnavailableException extends RuntimeException {
    public SpeechServiceUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
