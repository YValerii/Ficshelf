package com.ffreader.api.exception;

import java.util.List;

public class UnsupportedLanguageException extends RuntimeException {
    public UnsupportedLanguageException(String language, List<String> supported) {
        super(supported.isEmpty()
                ? "Language '" + language + "' is not available: the translation service has no language models installed yet"
                : "Language '" + language + "' is not available. Choose one of: " + String.join(", ", supported));
    }
}
