package com.enunas.backend.order;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * One buyer's founder thank-you (see V44). Read-only as an entity: every write is one of the
 * single-statement updates in {@link FounderNoteRepository}.
 */
@Entity
@Table(name = "founder_notes")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class FounderNote {

    @Id
    private Long buyerId;

    /** The next time a send may be attempted. */
    @Column(nullable = false)
    private LocalDateTime dueAt;

    /** After this the note is dropped. Retries move {@link #dueAt}, never this. */
    @Column(nullable = false)
    private LocalDateTime expiresAt;

    private LocalDateTime claimedAt;

    private LocalDateTime sentAt;
}
