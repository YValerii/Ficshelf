package com.ffreader.api.service;

import com.ffreader.api.service.queue.JobQueue;
import com.ffreader.api.config.FfreaderProperties;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.exception.FanficBusyException;
import com.ffreader.api.exception.FanficScrapeException;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.service.scraper.FanficScraperService;
import com.ffreader.api.service.scraper.ScrapedFanficInfo;
import com.ffreader.api.service.scraper.WebDriverFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openqa.selenium.WebDriver;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UpdateCheckServiceTest {

    private static final UUID ID = UUID.randomUUID();

    @Mock FanficRepository fanficRepository;
    @Mock FanficScraperService scraperService;
    @Mock WebDriverFactory webDriverFactory;

    private final JobRegistry jobRegistry = new JobRegistry();
    private final Fanfic fanfic = new Fanfic();
    private UpdateCheckService service;

    @BeforeEach
    void setUp() {
        fanfic.setId(ID);
        fanfic.setSourceUrl("https://www.fanfiction.net/s/123/1/Story");
        fanfic.setStatus(FanficStatus.PARSED);
        fanfic.setChaptersCount(3);
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic));
        when(webDriverFactory.newDriver()).thenAnswer(call -> mock(WebDriver.class));
        service = new UpdateCheckService(fanficRepository, scraperService, webDriverFactory, jobRegistry,
                Runnable::run, new FfreaderProperties(null, null, null, new FfreaderProperties.Updates(true), null),
                mock(JobHistory.class), new JobQueue(true));
    }

    @Test
    void storesTheChapterCountTheSiteReports() {
        when(scraperService.fetchInfo(any(), any())).thenReturn(info(5));
        fanfic.setUpdateCheckError("old error");

        service.requestCheck(ID);

        assertThat(fanfic.getRemoteChaptersCount()).isEqualTo(5);
        assertThat(fanfic.getChaptersCount()).isEqualTo(3);
        assertThat(fanfic.getLastCheckedAt()).isNotNull();
        assertThat(fanfic.getUpdateCheckError()).isNull();
        verify(fanficRepository).save(fanfic);
        assertThat(jobRegistry.isRunning(ID, JobRegistry.StoryJob.CHECK)).isFalse();
    }

    @Test
    void recordsWhyACheckFailed() {
        when(scraperService.fetchInfo(any(), any())).thenThrow(new FanficScrapeException("blocked"));

        service.requestCheck(ID);

        assertThat(fanfic.getUpdateCheckError()).isEqualTo("blocked");
        assertThat(fanfic.getRemoteChaptersCount()).isNull();
        assertThat(jobRegistry.tryReserveStory(ID, JobRegistry.StoryJob.PARSE)).isTrue();
    }

    @Test
    void refusesAStoryThatIsBeingLoaded() {
        jobRegistry.tryReserveStory(ID, JobRegistry.StoryJob.PARSE);

        assertThatThrownBy(() -> service.requestCheck(ID)).isInstanceOf(FanficBusyException.class);
        verify(webDriverFactory, never()).newDriver();
    }

    @Test
    void checkAllSkipsBusyStories() {
        Fanfic other = new Fanfic();
        other.setId(UUID.randomUUID());
        when(fanficRepository.findByStatusIn(any())).thenReturn(List.of(fanfic, other));
        when(scraperService.fetchInfo(any(), any())).thenReturn(info(4));
        jobRegistry.tryReserveStory(other.getId(), JobRegistry.StoryJob.PARSE);

        assertThat(service.requestCheckAll()).isTrue();

        assertThat(fanfic.getRemoteChaptersCount()).isEqualTo(4);
        verify(fanficRepository, never()).findById(other.getId());
    }

    private static ScrapedFanficInfo info(int chapters) {
        return new ScrapedFanficInfo("123", "Story", "", null, null, null, null, chapters, null, null, null, null, null);
    }
}
