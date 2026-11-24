package com.ffreader.api.controller;

import com.ffreader.api.dto.SettingsRequest;
import com.ffreader.api.dto.SettingsResponse;
import com.ffreader.api.service.LibraryDefaultsService;
import com.ffreader.api.service.SettingsService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** The library's defaults for newly added stories. */
@RestController
@RequestMapping("/api/settings")
public class SettingsController {

    private final SettingsService settingsService;
    private final LibraryDefaultsService libraryDefaultsService;

    public SettingsController(SettingsService settingsService, LibraryDefaultsService libraryDefaultsService) {
        this.settingsService = settingsService;
        this.libraryDefaultsService = libraryDefaultsService;
    }

    @GetMapping
    public SettingsResponse get() {
        return SettingsResponse.from(settingsService.get());
    }

    @PutMapping
    public SettingsResponse update(@Valid @RequestBody SettingsRequest request) {
        return SettingsResponse.from(settingsService.update(request.translateLanguages(), request.narrate()));
    }

    /** Gives stories already in the library whatever the defaults call for and they lack. */
    @PostMapping("/apply")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public LibraryDefaultsService.Applied apply() {
        return libraryDefaultsService.applyToLibrary();
    }
}
