package com.ffreader.api.service;

import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobRun;
import com.ffreader.api.domain.JobType;
import com.ffreader.api.repository.JobRunRepository;
import jakarta.persistence.criteria.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Records what background jobs did, for the history page. Recording never gets in the way of
 * the job itself: a failure to write the history is logged and otherwise ignored.
 */
@Slf4j
@Service
public class JobHistory {

    private static final int MAX_MESSAGE_LENGTH = 4000;
    private static final int MAX_TITLE_LENGTH = 512;

    private final JobRunRepository repository;
    private final Duration retention;

    public JobHistory(JobRunRepository repository,
                      @Value("${ffreader.history.retention:P90D}") Duration retention) {
        this.repository = repository;
        this.retention = retention;
    }

    /** How a finished job turned out, with its progress in its own unit (chapters, or stories). */
    public record Result(JobOutcome outcome, Integer done, Integer total, Integer failed, String message) {

        public static Result of(JobOutcome outcome, Integer done, Integer total, String message) {
            return new Result(outcome, done, total, null, message);
        }
    }

    /** Filters for {@link #list}; null fields don't filter. */
    public record Filter(List<JobType> type, List<JobOutcome> outcome, UUID fanficId, String q) {
    }

    /** @return the run's id for {@link #finish}, or null if it could not be recorded */
    public UUID start(JobType type, Fanfic fanfic, String target) {
        return start(type, fanfic != null ? fanfic.getId() : null, titleOf(fanfic), target);
    }

    public UUID start(JobType type, UUID fanficId, String title, String target) {
        try {
            JobRun run = new JobRun();
            run.setType(type);
            run.setFanficId(fanficId);
            run.setFanficTitle(truncate(title, MAX_TITLE_LENGTH));
            run.setTarget(target);
            return repository.save(run).getId();
        } catch (RuntimeException e) {
            log.warn("Could not record the start of a {} job: {}", type, e.getMessage());
            return null;
        }
    }

    /**
     * Records how the run ended.
     *
     * @param title the story's title now, which a first load only learns while it runs; null keeps it
     */
    public void finish(UUID runId, String title, Result result) {
        if (runId == null) {
            return;
        }
        try {
            repository.findById(runId).ifPresent(run -> {
                if (title != null) {
                    run.setFanficTitle(truncate(title, MAX_TITLE_LENGTH));
                }
                apply(run, result);
                repository.save(run);
            });
        } catch (RuntimeException e) {
            log.warn("Could not record the end of job run {}: {}", runId, e.getMessage());
        }
    }

    /** Records a job that is over as soon as it starts, such as a delete. */
    public void record(JobType type, Fanfic fanfic, String target, Result result) {
        record(type, fanfic != null ? fanfic.getId() : null, titleOf(fanfic), target, result);
    }

    public void record(JobType type, UUID fanficId, String title, String target, Result result) {
        try {
            JobRun run = new JobRun();
            run.setType(type);
            run.setFanficId(fanficId);
            run.setFanficTitle(truncate(title, MAX_TITLE_LENGTH));
            run.setTarget(target);
            apply(run, result);
            repository.save(run);
        } catch (RuntimeException e) {
            log.warn("Could not record a {} job: {}", type, e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public Page<JobRun> list(Filter filter, Pageable pageable) {
        return repository.findAll(toSpecification(filter), pageable);
    }

    /** Deletes every finished run; running ones stay until they finish. */
    @Transactional
    public int clear() {
        return repository.deleteFinishedBefore(Instant.now().plusSeconds(1));
    }

    /** Runs that were going when the API stopped will never finish; their work is resumed by new runs. */
    @Transactional
    public int markInterrupted() {
        return repository.changeOutcome(JobOutcome.RUNNING, JobOutcome.INTERRUPTED, Instant.now());
    }

    @Scheduled(fixedDelayString = "PT12H", initialDelayString = "PT10M")
    @Transactional
    public void prune() {
        if (retention.isZero() || retention.isNegative()) {
            return;
        }
        int deleted = repository.deleteFinishedBefore(Instant.now().minus(retention));
        if (deleted > 0) {
            log.info("Deleted {} job history entries older than {}", deleted, retention);
        }
    }

    static Specification<JobRun> toSpecification(Filter filter) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (filter.type() != null && !filter.type().isEmpty()) {
                predicates.add(root.get("type").in(filter.type()));
            }
            if (filter.outcome() != null && !filter.outcome().isEmpty()) {
                predicates.add(root.get("outcome").in(filter.outcome()));
            }
            if (filter.fanficId() != null) {
                predicates.add(cb.equal(root.get("fanficId"), filter.fanficId()));
            }
            if (filter.q() != null && !filter.q().isBlank()) {
                String pattern = FanficFilter.contains(filter.q());
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("fanficTitle")), pattern, '\\'),
                        cb.like(cb.lower(root.get("message")), pattern, '\\')));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    private static void apply(JobRun run, Result result) {
        run.setOutcome(result.outcome());
        run.setDoneCount(result.done());
        run.setTotalCount(result.total());
        run.setFailedCount(result.failed());
        run.setMessage(truncate(result.message(), MAX_MESSAGE_LENGTH));
        run.setFinishedAt(Instant.now());
    }

    private static String titleOf(Fanfic fanfic) {
        if (fanfic == null) {
            return null;
        }
        return fanfic.getTitle() != null ? fanfic.getTitle() : fanfic.getSourceUrl();
    }

    private static String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max - 1) + "…";
    }
}
