package com.ffreader.api.exception;

import java.util.UUID;

public class NothingToTranslateException extends RuntimeException {
    public NothingToTranslateException(UUID fanficId) {
        super("Fanfic " + fanficId + " has no loaded chapters to translate yet");
    }
}
