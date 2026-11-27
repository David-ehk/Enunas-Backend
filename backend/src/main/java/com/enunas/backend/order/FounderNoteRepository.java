package com.enunas.backend.order;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface FounderNoteRepository extends JpaRepository<FounderNote, Long> {

    /**
     * One row per buyer. The caller only gets here when the buyer has no other paid order, so an
     * existing row means the earlier one was cancelled: the delay starts over, unless already claimed.
     */
    @Modifying
    @Query(value = "INSERT INTO founder_notes (buyer_id, due_at, expires_at) VALUES (:buyerId, :dueAt, :expiresAt)"
            + " ON CONFLICT (buyer_id) DO UPDATE SET due_at = EXCLUDED.due_at, expires_at = EXCLUDED.expires_at"
            + " WHERE founder_notes.claimed_at IS NULL", nativeQuery = true)
    void schedule(@Param("buyerId") Long buyerId, @Param("dueAt") LocalDateTime dueAt,
                  @Param("expiresAt") LocalDateTime expiresAt);

    @Query("SELECT n.buyerId FROM FounderNote n WHERE n.claimedAt IS NULL AND n.dueAt <= :now"
            + " AND n.expiresAt > :now ORDER BY n.dueAt")
    List<Long> findDueBuyerIds(@Param("now") LocalDateTime now);

    /** @return 1 if this caller now owns the send, 0 if someone else already does. */
    @Modifying
    @Query("UPDATE FounderNote n SET n.claimedAt = :now WHERE n.buyerId = :buyerId AND n.claimedAt IS NULL")
    int claim(@Param("buyerId") Long buyerId, @Param("now") LocalDateTime now);

    @Modifying
    @Query("UPDATE FounderNote n SET n.claimedAt = NULL, n.dueAt = :retryAt WHERE n.buyerId = :buyerId")
    void release(@Param("buyerId") Long buyerId, @Param("retryAt") LocalDateTime retryAt);

    @Modifying
    @Query("UPDATE FounderNote n SET n.sentAt = :now WHERE n.buyerId = :buyerId")
    void markSent(@Param("buyerId") Long buyerId, @Param("now") LocalDateTime now);
}
