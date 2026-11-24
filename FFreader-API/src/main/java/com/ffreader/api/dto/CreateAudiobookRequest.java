package com.ffreader.api.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * @param source  "original", or the language code of a translation
 * @param voice   a voice id from /api/audio/voices; null for the language's default voice
 * @param speaker for voices with several speakers; null for the first
 */
public record CreateAudiobookRequest(@NotBlank String source, String voice, String speaker) {
}
