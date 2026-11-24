package com.ffreader.api.exception;

/** An edition that is neither "original" nor a language code. */
public class InvalidEditionException extends RuntimeException {
    public InvalidEditionException(String message) {
        super(message);
    }
}
