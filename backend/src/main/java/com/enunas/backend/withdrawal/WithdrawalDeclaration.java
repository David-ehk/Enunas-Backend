package com.enunas.backend.withdrawal;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

/** Legal record of a Widerruf declaration (§ 356a BGB). Never updated after insert. */
@Entity
@Table(name = "withdrawal_declaration")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WithdrawalDeclaration {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long orderId;

    @Column(nullable = false)
    private String email;

    @Column(nullable = false)
    private Instant receivedAt;

    /** SHA-256(ip + jwt secret); the raw IP is never stored. */
    @Column(nullable = false)
    private String ipHash;

    private String note;

    @ElementCollection
    @CollectionTable(name = "withdrawal_declaration_item", joinColumns = @JoinColumn(name = "declaration_id"))
    @Column(name = "order_item_id")
    @Builder.Default
    private Set<Long> orderItemIds = new HashSet<>();
}
