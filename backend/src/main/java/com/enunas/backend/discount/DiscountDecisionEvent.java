package com.enunas.backend.discount;

/** Published when an admin approves or rejects a brand code. {@code rejectionReason} is null for an approval. */
public record DiscountDecisionEvent(String to, String code, String rejectionReason) {}
