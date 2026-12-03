package com.enunas.backend.business.entry;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "business_entry_history")
@Getter
@Setter
@NoArgsConstructor
public class EntryHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long entryId;

    @Column(nullable = false)
    private LocalDateTime changedAt;

    @Column(nullable = false)
    private String adminEmail;

    /** CREATE, EDIT or VOID. */
    @Column(nullable = false)
    private String action;

    @Column(columnDefinition = "TEXT")
    private String previousValues;
}
