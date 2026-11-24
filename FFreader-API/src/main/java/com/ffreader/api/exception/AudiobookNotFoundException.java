package com.ffreader.api.exception;

import java.util.UUID;

public class AudiobookNotFoundException extends RuntimeException {
    public AudiobookNotFoundException(UUID fanficId, String source) {
        super("Fanfic " + fanficId + " has no '" + source + "' audiobook");
    }
}
