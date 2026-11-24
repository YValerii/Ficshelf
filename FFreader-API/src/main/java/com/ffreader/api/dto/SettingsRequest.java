package com.ffreader.api.dto;

import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * @param translateLanguages languages every new story is translated into; empty for none
 * @param narrate            narrate every new story and translation
 */
public record SettingsRequest(@NotNull List<String> translateLanguages, boolean narrate) {
}
