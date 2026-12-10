package com.enunas.backend.product.dto;

import com.enunas.backend.product.EconomicOperators;
import com.enunas.backend.validation.NoHtml;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;

/** GPSR contact block of a request; unwrapped into the owning DTO so the JSON stays flat. */
public record EconomicOperatorsRequest(
        @Size(max = 500) @NoHtml String manufacturerName,
        @Size(max = 500) @NoHtml String manufacturerAddress,
        @Size(max = 500) @Email String manufacturerEmail,
        @Size(max = 500) @NoHtml String euResponsibleName,
        @Size(max = 500) @NoHtml String euResponsibleAddress,
        @Size(max = 500) @Email String euResponsibleEmail) {

    public static final EconomicOperatorsRequest EMPTY =
            new EconomicOperatorsRequest(null, null, null, null, null, null);

    public EconomicOperators toValue() {
        return new EconomicOperators(manufacturerName, manufacturerAddress, manufacturerEmail,
                euResponsibleName, euResponsibleAddress, euResponsibleEmail);
    }
}
