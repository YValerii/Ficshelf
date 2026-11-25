package com.ffreader.api.domain;

public enum TranslationStatus {
    /** Waiting for a worker, or for the story's own job to finish. */
    PENDING,
    /** Chapters are being translated. */
    TRANSLATING,
    /** Every loaded chapter is translated and the PDF was generated. */
    TRANSLATED,
    /** Some chapters are translated, or PDF generation failed; see errorMessage. */
    TRANSLATED_PARTIALLY,
    /** Nothing could be translated; see errorMessage. */
    FAILED,
    /** Stopped on request. Chapters translated until then are kept; translating again continues from there. */
    CANCELLED
}
