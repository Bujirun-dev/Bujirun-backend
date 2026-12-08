package com.bujirun.bujirun.domain.itinerary.vote.repository;

import com.bujirun.bujirun.domain.itinerary.vote.entity.ItineraryVoteSession;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

public interface ItineraryVoteSessionRepository extends JpaRepository<ItineraryVoteSession, UUID> {

    Optional<ItineraryVoteSession> findFirstByGroupIdAndStatusOrderByCreatedAtDesc(UUID groupId, String status);

    boolean existsByGroupIdAndStatusIn(UUID groupId, Collection<String> statuses);

    // 생성 도중 서버가 내려가 "generating"으로 남은 자리를 비운다.
    @Modifying
    @Query("delete from ItineraryVoteSession s where s.groupId = :groupId "
            + "and s.status = 'generating' and s.createdAt < :cutoff")
    int deleteStaleGenerating(@Param("groupId") UUID groupId, @Param("cutoff") LocalDateTime cutoff);

}