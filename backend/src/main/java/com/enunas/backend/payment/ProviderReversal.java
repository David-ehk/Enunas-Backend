package com.enunas.backend.payment;

import java.math.BigDecimal;

/** Money the provider reports as going back to the customer: a refund or a chargeback. */
public record ProviderReversal(Type type, String reference, BigDecimal amount) {

    public enum Type { REFUND, CHARGEBACK }
}
