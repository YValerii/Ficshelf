package com.ffreader.api.dto;

import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobRun;
import com.ffreader.api.domain.JobType;

import java.time.Instant;
import java.util.UUID;

/**
 * One job run in the history.
 *
 * @param storyExists false once the story has been deleted, so the UI doesn't offer to open it
 */
public record JobRunResponse(
        UUID id,
        JobType type,
        JobOutcome outcome,
        UUID fanficId,
        String fanficTitle,
        boolean storyExists,
        String target,
        Instant startedAt,
        Instant finishedAt,
        Long durationMs,
        Integer done,
        Integer total,
        Integer failed,
        String message
) {
    public static JobRunResponse from(JobRun run, boolean storyExists) {
        Long duration = run.getFinishedAt() != null
                ? run.getFinishedAt().toEpochMilli() - run.getStartedAt().toEpochMilli()
                : null;
        return new JobRunResponse(run.getId(), run.getType(), run.getOutcome(), run.getFanficId(),
                run.getFanficTitle(), storyExists, run.getTarget(), run.getStartedAt(), run.getFinishedAt(), duration,
                run.getDoneCount(), run.getTotalCount(), run.getFailedCount(), run.getMessage());
    }
}
