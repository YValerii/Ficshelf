package com.ffreader.api.repository;

import com.ffreader.api.domain.Fanfic;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Modifying;

import com.ffreader.api.domain.FanficStatus;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FanficRepository extends JpaRepository<Fanfic, UUID>, JpaSpecificationExecutor<Fanfic> {

    Optional<Fanfic> findByExternalId(String externalId);

    boolean existsByExternalId(String externalId);

    List<Fanfic> findByStatusIn(Collection<FanficStatus> statuses);

    long countByStatus(FanficStatus status);

    /**
     * Clears the "apply the library's defaults" flag, and says whether this call was the one that
     * cleared it, so the defaults apply exactly once even if two loads finish together.
     */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("update Fanfic f set f.defaultsPending = false where f.id = :id and f.defaultsPending = true")
    int claimDefaults(@Param("id") UUID id);

    /** Marks a story as a favorite, or not; says whether the story exists. */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("update Fanfic f set f.favorite = :favorite where f.id = :id")
    int setFavorite(@Param("id") UUID id, @Param("favorite") boolean favorite);

    /** Sets the reader's own score, 0 to clear it; says whether the story exists. */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("update Fanfic f set f.myRating = :rating where f.id = :id")
    int setMyRating(@Param("id") UUID id, @Param("rating") int rating);
}
