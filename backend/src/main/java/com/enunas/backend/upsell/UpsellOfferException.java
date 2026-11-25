package com.enunas.backend.upsell;

/** An upsell offer that can't be applied to this checkout — answered 422 with a German message. */
public class UpsellOfferException extends RuntimeException {
    public UpsellOfferException(String message) {
        super(message);
    }
}
