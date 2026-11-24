package com.ffreader.api.exception;

import java.util.UUID;

public class TranslationNotFoundException extends RuntimeException {
    public TranslationNotFoundException(UUID fanficId, String language) {
        super("Fanfic " + fanficId + " has no '" + language + "' translation");
    }
}
