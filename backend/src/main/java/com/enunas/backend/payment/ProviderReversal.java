package com.enunas.backend.payment;

import java.math.BigDecimal;

/**
 * Money the provider reports as going back to the customer: a refund or a chargeback.
 *
 * @param claimKey the claim the app sent this refund for; null when it was made elsewhere
 */
public record ProviderReversal(Type type, String reference, BigDecimal amount, String claimKey) {

    public enum Type { REFUND, CHARGEBACK }

    public ProviderReversal(Type type, String reference, BigDecimal amount) {
        this(type, reference, amount, null);
    }
}
