package com.ffreader.api.repository;

import com.ffreader.api.domain.ReadingPosition;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReadingPositionRepository extends JpaRepository<ReadingPosition, UUID> {

    List<ReadingPosition> findByFanficIdOrderBySourceAsc(UUID fanficId);

    List<ReadingPosition> findByFanficIdIn(Collection<UUID> fanficIds);

    Optional<ReadingPosition> findByFanficIdAndSource(UUID fanficId, String source);

    @Modifying
    @Transactional
    void deleteByFanficIdAndSource(UUID fanficId, String source);
}
