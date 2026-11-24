package com.ffreader.api.exception;

import java.util.UUID;

public class ChapterNotFoundException extends RuntimeException {
    public ChapterNotFoundException(UUID fanficId, String source, int chapter) {
        super("The '" + source + "' edition of fanfic " + fanficId + " has no chapter " + chapter);
    }
}
