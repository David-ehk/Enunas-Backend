package com.enunas.backend.product.productlisting;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** One gross price a listing charged, from {@code validFrom} on. Append-only. */
@Entity
@Table(name = "listing_price_history")
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class ListingPricePoint {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long listingId;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal price;

    @Column(nullable = false)
    private boolean onSale;

    @Column(nullable = false)
    private LocalDateTime validFrom;
}
