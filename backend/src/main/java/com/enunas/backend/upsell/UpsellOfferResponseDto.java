package com.enunas.backend.upsell;

import com.enunas.backend.product.dto.ProductResponseDto;
import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;
import java.time.Instant;

/** {@code serverNow} lets the client correct its countdown for clock skew. */
@Getter
@Builder
public class UpsellOfferResponseDto {
    private boolean eligible;
    private Long offerId;
    private UpsellStatus status;
    private Integer percent;
    private Instant offeredAt;
    private Instant expiresAt;
    private Instant serverNow;
    private ProductResponseDto product;
    private Long listingId;
    private BigDecimal listPrice;
    private BigDecimal offerPrice;
}
