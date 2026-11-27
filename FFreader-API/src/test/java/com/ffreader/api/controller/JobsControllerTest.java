package com.ffreader.api.controller;

import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobRun;
import com.ffreader.api.domain.JobType;
import com.ffreader.api.exception.GlobalExceptionHandler;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.service.JobHistory;
import com.ffreader.api.service.RetryService;
import com.ffreader.api.service.queue.JobQueue;
import com.ffreader.api.service.queue.Stage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class JobsControllerTest {

    private static final UUID LIVE = UUID.randomUUID();
    private static final UUID DELETED = UUID.randomUUID();

    @Mock JobHistory jobHistory;
    @Mock RetryService retryService;
    @Mock FanficRepository fanficRepository;

    private final JobQueue jobQueue = new JobQueue(true);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new JobsController(jobHistory, retryService, fanficRepository, jobQueue))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void countsTheQueuedJobsPerStage() throws Exception {
        jobQueue.enter(Stage.METADATA);
        jobQueue.enter(Stage.METADATA);
        jobQueue.enter(Stage.CONTENT);
        jobQueue.enter(Stage.AUDIO);

        mvc.perform(get("/api/jobs/queue"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata").value(2))
                .andExpect(jsonPath("$.content").value(1))
                .andExpect(jsonPath("$.translation").value(0))
                .andExpect(jsonPath("$.audio").value(1))
                .andExpect(jsonPath("$.total").value(4));
    }

    @Test
    void listsTheHistoryNewestFirstWithFiltersAndWhetherTheStoryStillExists() throws Exception {
        JobRun translate = run(LIVE, JobType.TRANSLATE, JobOutcome.PARTIAL);
        translate.setTarget("uk");
        translate.setDoneCount(3);
        translate.setTotalCount(5);
        JobRun delete = run(DELETED, JobType.DELETE, JobOutcome.SUCCEEDED);
        when(jobHistory.list(any(), any())).thenAnswer(call ->
                new PageImpl<>(List.of(translate, delete), call.<Pageable>getArgument(1), 2));
        Fanfic live = new Fanfic();
        live.setId(LIVE);
        when(fanficRepository.findAllById(any())).thenReturn(List.of(live));

        mvc.perform(get("/api/jobs/history")
                        .param("type", "TRANSLATE", "DELETE")
                        .param("outcome", "PARTIAL")
                        .param("q", "story")
                        .param("size", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].type").value("TRANSLATE"))
                .andExpect(jsonPath("$.content[0].target").value("uk"))
                .andExpect(jsonPath("$.content[0].done").value(3))
                .andExpect(jsonPath("$.content[0].total").value(5))
                .andExpect(jsonPath("$.content[0].durationMs").value(1500))
                .andExpect(jsonPath("$.content[0].storyExists").value(true))
                .andExpect(jsonPath("$.content[1].storyExists").value(false))
                .andExpect(jsonPath("$.size").value(100));

        ArgumentCaptor<JobHistory.Filter> filter = ArgumentCaptor.forClass(JobHistory.Filter.class);
        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(jobHistory).list(filter.capture(), page.capture());
        assertThat(filter.getValue().type()).containsExactly(JobType.TRANSLATE, JobType.DELETE);
        assertThat(filter.getValue().outcome()).containsExactly(JobOutcome.PARTIAL);
        assertThat(filter.getValue().q()).isEqualTo("story");
        assertThat(page.getValue().getSort().getOrderFor("startedAt").isDescending()).isTrue();
    }

    @Test
    void clearsTheHistory() throws Exception {
        mvc.perform(delete("/api/jobs/history")).andExpect(status().isNoContent());
        verify(jobHistory).clear();
    }

    @Test
    void summarizesWhatFailed() throws Exception {
        when(retryService.summary()).thenReturn(new RetryService.Summary(
                new RetryService.Counts(2, 1), new RetryService.Counts(0, 3), new RetryService.Counts(1, 0)));

        mvc.perform(get("/api/jobs/failed"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stories.failed").value(2))
                .andExpect(jsonPath("$.translations.partial").value(3))
                .andExpect(jsonPath("$.audiobooks.failed").value(1));
    }

    @Test
    void retriesEverythingWithoutABody() throws Exception {
        when(retryService.retryFailed(RetryService.Request.ALL)).thenReturn(new RetryService.Retried(2, 1, 0, 1));

        mvc.perform(post("/api/jobs/retry-failed"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.stories").value(2))
                .andExpect(jsonPath("$.skipped").value(1));
    }

    @Test
    void retriesOnlyTheKindsTheBodyNames() throws Exception {
        when(retryService.retryFailed(any())).thenReturn(new RetryService.Retried(0, 4, 0, 0));

        mvc.perform(post("/api/jobs/retry-failed")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"stories\":false,\"translations\":true,\"audiobooks\":false,\"includePartial\":false}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.translations").value(4));

        verify(retryService).retryFailed(new RetryService.Request(false, true, false, false));
    }

    private static JobRun run(UUID fanficId, JobType type, JobOutcome outcome) {
        JobRun run = new JobRun();
        run.setId(UUID.randomUUID());
        run.setFanficId(fanficId);
        run.setFanficTitle("Story");
        run.setType(type);
        run.setOutcome(outcome);
        run.setStartedAt(Instant.parse("2026-11-25T10:00:00Z"));
        run.setFinishedAt(Instant.parse("2026-11-25T10:00:01.500Z"));
        return run;
    }
}
