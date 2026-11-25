package com.ffreader.api.repository;

import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.UUID;

public interface JobRunRepository extends JpaRepository<JobRun, UUID>, JpaSpecificationExecutor<JobRun> {

    @Modifying
    @Query("UPDATE JobRun r SET r.outcome = :to, r.finishedAt = :now WHERE r.outcome = :from")
    int changeOutcome(@Param("from") JobOutcome from, @Param("to") JobOutcome to, @Param("now") Instant now);

    @Modifying
    @Query("DELETE FROM JobRun r WHERE r.outcome <> com.ffreader.api.domain.JobOutcome.RUNNING AND r.startedAt < :before")
    int deleteFinishedBefore(@Param("before") Instant before);
}
