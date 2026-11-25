package com.enunas.backend.storefront;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Set;

/** A paid order line; {@code segments} never contains STAR. */
public record QualifyingLine(long productId, Set<Segment> segments, BigDecimal amount, LocalDateTime paidAt) {
}
