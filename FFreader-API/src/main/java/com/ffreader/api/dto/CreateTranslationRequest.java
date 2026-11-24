package com.ffreader.api.dto;

import jakarta.validation.constraints.NotBlank;

/** @param language ISO 639-1 code of the target language, e.g. "uk" */
public record CreateTranslationRequest(
        @NotBlank(message = "language must not be blank")
        String language
) {
}
