package com.enunas.backend.product.dto;

import com.enunas.backend.product.EconomicOperators;
import com.enunas.backend.product.Product;

/**
 * GPSR data as shown to the customer: each product value if non-blank, else the brand default.
 * {@code complete} = no required field missing (rule lives in {@link Product#missingSafetyFields()}).
 */
public record ProductSafetyDto(
        String manufacturerName, String manufacturerAddress, String manufacturerEmail,
        String euResponsibleName, String euResponsibleAddress, String euResponsibleEmail,
        String safetyInformation, boolean complete) {

    public static ProductSafetyDto resolve(Product p) {
        EconomicOperators r = p.resolvedOperators();
        String info = p.getSafetyInformation();
        return new ProductSafetyDto(r.getManufacturerName(), r.getManufacturerAddress(), r.getManufacturerEmail(),
                r.getEuResponsibleName(), r.getEuResponsibleAddress(), r.getEuResponsibleEmail(),
                info == null || info.isBlank() ? null : info, p.missingSafetyFields().isEmpty());
    }
}
