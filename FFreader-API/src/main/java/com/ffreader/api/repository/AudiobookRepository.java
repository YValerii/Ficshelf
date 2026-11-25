package com.ffreader.api.repository;

import com.ffreader.api.domain.AudioStatus;
import com.ffreader.api.domain.Audiobook;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AudiobookRepository extends JpaRepository<Audiobook, UUID> {

    List<Audiobook> findByFanficIdOrderBySourceAsc(UUID fanficId);

    List<Audiobook> findByFanficIdIn(Collection<UUID> fanficIds);

    Optional<Audiobook> findByFanficIdAndSource(UUID fanficId, String source);

    List<Audiobook> findByStatusIn(Collection<AudioStatus> statuses);

    long countByStatus(AudioStatus status);

    /** @return 1 if saved, 0 if there is no such audiobook */
    @Modifying
    @Transactional
    @Query("""
            update Audiobook a set a.lastChapter = :chapter, a.lastPositionSeconds = :position,
                   a.playbackRate = :rate, a.lastListenedAt = :at
            where a.fanficId = :fanficId and a.source = :source""")
    int savePosition(@Param("fanficId") UUID fanficId, @Param("source") String source,
                     @Param("chapter") int chapter, @Param("position") double position,
                     @Param("rate") Double rate, @Param("at") Instant at);
}
