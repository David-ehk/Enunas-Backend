package com.enunas.backend.upsell;

/**
 * Stored: NOT_ELIGIBLE, OFFERED, REDEEMED. EXPIRED is never stored; it is what an OFFERED offer
 * reads as once its deadline has passed (see {@link UpsellOffer#statusAt}).
 */
public enum UpsellStatus {
    NOT_ELIGIBLE, OFFERED, REDEEMED, EXPIRED
}
