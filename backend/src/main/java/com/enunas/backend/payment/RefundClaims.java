package com.enunas.backend.payment;

import java.time.Duration;
import java.time.LocalDateTime;

/** The one rule for every kind of refund: from when on a claim without a recorded refund is stuck, not in flight. */
public final class RefundClaims {

    public static final Duration STUCK_AFTER = Duration.ofMinutes(5);

    private RefundClaims() {}

    /** Age of 5 minutes or more. */
    public static boolean isStuck(LocalDateTime claimedAt, LocalDateTime now) {
        return !claimedAt.isAfter(now.minus(STUCK_AFTER));
    }
}
