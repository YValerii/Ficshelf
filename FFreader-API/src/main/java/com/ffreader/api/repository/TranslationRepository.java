package com.ffreader.api.repository;

import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.TranslationStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TranslationRepository extends JpaRepository<FanficTranslation, UUID> {

    List<FanficTranslation> findByFanficIdOrderByLanguageAsc(UUID fanficId);

    List<FanficTranslation> findByFanficIdIn(Collection<UUID> fanficIds);

    Optional<FanficTranslation> findByFanficIdAndLanguage(UUID fanficId, String language);

    List<FanficTranslation> findByStatusIn(Collection<TranslationStatus> statuses);

    long countByStatus(TranslationStatus status);
}
