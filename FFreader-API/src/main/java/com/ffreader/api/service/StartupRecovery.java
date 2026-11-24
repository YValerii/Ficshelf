package com.ffreader.api.service;

import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.translation.TranslationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.List;

/**
 * Jobs live in memory, so a restart leaves stories and translations stuck as queued or running.
 * This picks them up again: stories continue with their missing chapters instead of starting over.
 */
@Slf4j
@Component
public class StartupRecovery {

    private final FanficRepository fanficRepository;
    private final FanficService fanficService;
    private final TranslationService translationService;
    private final AudioService audioService;

    public StartupRecovery(FanficRepository fanficRepository,
                           FanficService fanficService,
                           TranslationService translationService,
                           AudioService audioService) {
        this.fanficRepository = fanficRepository;
        this.fanficService = fanficService;
        this.translationService = translationService;
        this.audioService = audioService;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void resumeInterruptedJobs() {
        List<Fanfic> interrupted = fanficRepository.findByStatusIn(EnumSet.of(FanficStatus.PENDING, FanficStatus.PARSING));
        for (Fanfic fanfic : interrupted) {
            try {
                fanficService.loadMissing(fanfic.getId());
            } catch (Exception e) {
                log.warn("Could not resume fanfic {}: {}", fanfic.getId(), e.getMessage());
            }
        }
        if (!interrupted.isEmpty()) {
            log.info("Resumed {} interrupted stories", interrupted.size());
        }
        // Translations of the stories above start when those finish; this starts the rest.
        try {
            translationService.resumeInterrupted();
        } catch (Exception e) {
            log.warn("Could not resume interrupted translations: {}", e.getMessage());
        }
        try {
            audioService.resumeInterrupted();
        } catch (Exception e) {
            log.warn("Could not resume interrupted audiobooks: {}", e.getMessage());
        }
    }
}
