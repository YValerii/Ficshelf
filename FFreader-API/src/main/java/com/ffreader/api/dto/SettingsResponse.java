package com.ffreader.api.dto;

import com.ffreader.api.service.SettingsService;

import java.util.List;

public record SettingsResponse(List<String> translateLanguages, boolean narrate) {

    public static SettingsResponse from(SettingsService.Defaults defaults) {
        return new SettingsResponse(defaults.translateLanguages(), defaults.narrate());
    }
}
