package com.ffreader.api.controller;

import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobRun;
import com.ffreader.api.domain.JobType;
import com.ffreader.api.dto.JobRunResponse;
import com.ffreader.api.dto.PageResponse;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.service.JobHistory;
import com.ffreader.api.service.RetryService;
import com.ffreader.api.service.queue.JobQueue;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** The history of background jobs, and retrying the ones that failed. */
@RestController
@RequestMapping("/api/jobs")
public class JobsController {

    private static final int MAX_PAGE_SIZE = 100;

    private final JobHistory jobHistory;
    private final RetryService retryService;
    private final FanficRepository fanficRepository;
    private final JobQueue jobQueue;

    public JobsController(JobHistory jobHistory, RetryService retryService, FanficRepository fanficRepository,
                          JobQueue jobQueue) {
        this.jobQueue = jobQueue;
        this.jobHistory = jobHistory;
        this.retryService = retryService;
        this.fanficRepository = fanficRepository;
    }

    /** Newest first. Every filter is optional; type and outcome can be repeated. */
    @GetMapping("/history")
    public PageResponse<JobRunResponse> history(@RequestParam(required = false) List<JobType> type,
                                                @RequestParam(required = false) List<JobOutcome> outcome,
                                                @RequestParam(required = false) UUID fanficId,
                                                @RequestParam(required = false) String q,
                                                @RequestParam(defaultValue = "0") int page,
                                                @RequestParam(defaultValue = "25") int size) {
        PageRequest pageable = PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, MAX_PAGE_SIZE),
                Sort.by(Sort.Direction.DESC, "startedAt"));
        Page<JobRun> runs = jobHistory.list(new JobHistory.Filter(type, outcome, fanficId, q), pageable);
        Set<UUID> ids = new HashSet<>();
        runs.forEach(r -> {
            if (r.getFanficId() != null) {
                ids.add(r.getFanficId());
            }
        });
        Set<UUID> existing = new HashSet<>();
        fanficRepository.findAllById(ids).forEach(f -> existing.add(f.getId()));
        return PageResponse.from(runs.map(r -> JobRunResponse.from(r,
                r.getFanficId() != null && existing.contains(r.getFanficId()))));
    }

    /** Jobs queued or running now, per stage, in the order they run: details, chapters, translations, audio. */
    public record QueueResponse(int metadata, int content, int translation, int audio, int total) {
    }

    @GetMapping("/queue")
    public QueueResponse queue() {
        JobQueue.Snapshot s = jobQueue.snapshot();
        return new QueueResponse(s.metadata(), s.content(), s.translation(), s.audio(), s.total());
    }

    /** Deletes every finished entry. */
    @DeleteMapping("/history")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clearHistory() {
        jobHistory.clear();
    }

    /** How many stories, translations and audiobooks failed or finished partly, as they are now. */
    @GetMapping("/failed")
    public RetryService.Summary failed() {
        return retryService.summary();
    }

    /** Retries them all, or only the kinds the body names. */
    @PostMapping("/retry-failed")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public RetryService.Retried retryFailed(@RequestBody(required = false) RetryService.Request request) {
        return retryService.retryFailed(Objects.requireNonNullElse(request, RetryService.Request.ALL));
    }
}
