package com.ffreader.api.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** One run of a background job, kept for the job history. */
@Entity
@Table(name = "job_runs")
@Getter
@Setter
@NoArgsConstructor
public class JobRun {

    @Id
    @GeneratedValue
    private UUID id;

    /** Kept after the story is deleted, so its history still says what it was. */
    @Column(name = "fanfic_id")
    private UUID fanficId;

    @Column(name = "fanfic_title", length = 512)
    private String fanficTitle;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private JobType type;

    @Column(length = 16)
    private String target;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private JobOutcome outcome = JobOutcome.RUNNING;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt = Instant.now();

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "done_count")
    private Integer doneCount;

    @Column(name = "total_count")
    private Integer totalCount;

    @Column(name = "failed_count")
    private Integer failedCount;

    @Column(columnDefinition = "TEXT")
    private String message;
}
