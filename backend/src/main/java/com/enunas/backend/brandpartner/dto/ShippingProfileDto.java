package com.enunas.backend.brandpartner.dto;

import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfile;

import java.math.BigDecimal;

/**
 * A brand's stored shipping profile, as the brand itself and admins see it. All fields null when the
 * brand has none; {@code shippingCost} null = platform default, 0 = free shipping.
 */
public record ShippingProfileDto(BigDecimal shippingCost, BigDecimal freeShippingThreshold,
                                 String originCountry, Integer avgShippingDays) {

    public static ShippingProfileDto of(BrandShippingProfile profile) {
        return profile == null ? new ShippingProfileDto(null, null, null, null)
                : new ShippingProfileDto(profile.getShippingCost(), profile.getFreeShippingThreshold(),
                        profile.getOriginCountry(), profile.getAvgShippingDays());
    }
}
