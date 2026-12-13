package com.enunas.backend.product;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * GPSR manufacturer + EU-responsible contact block, embedded in both {@code BrandPartner} (defaults)
 * and {@code Product} (overrides). Blank = not set.
 */
@Embeddable
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class EconomicOperators {

    @Column(columnDefinition = "TEXT")
    private String manufacturerName;
    @Column(columnDefinition = "TEXT")
    private String manufacturerAddress;
    @Column(columnDefinition = "TEXT")
    private String manufacturerEmail;
    @Column(columnDefinition = "TEXT")
    private String euResponsibleName;
    @Column(columnDefinition = "TEXT")
    private String euResponsibleAddress;
    @Column(columnDefinition = "TEXT")
    private String euResponsibleEmail;

    /** Copies every non-null field of {@code other} over this one (null = keep current). */
    public void merge(EconomicOperators other) {
        if (other.manufacturerName != null) manufacturerName = other.manufacturerName;
        if (other.manufacturerAddress != null) manufacturerAddress = other.manufacturerAddress;
        if (other.manufacturerEmail != null) manufacturerEmail = other.manufacturerEmail;
        if (other.euResponsibleName != null) euResponsibleName = other.euResponsibleName;
        if (other.euResponsibleAddress != null) euResponsibleAddress = other.euResponsibleAddress;
        if (other.euResponsibleEmail != null) euResponsibleEmail = other.euResponsibleEmail;
    }

    /** Each field of this if non-blank, else the (non-blank) {@code defaults}; unresolved = null. */
    public EconomicOperators resolveOver(EconomicOperators defaults) {
        return new EconomicOperators(
                pick(manufacturerName, defaults.manufacturerName),
                pick(manufacturerAddress, defaults.manufacturerAddress),
                pick(manufacturerEmail, defaults.manufacturerEmail),
                pick(euResponsibleName, defaults.euResponsibleName),
                pick(euResponsibleAddress, defaults.euResponsibleAddress),
                pick(euResponsibleEmail, defaults.euResponsibleEmail));
    }

    /** A copy with blank fields as null, the form {@link #missingFields} checks. */
    public EconomicOperators normalized() {
        return resolveOver(new EconomicOperators());
    }

    /** JSON names of required-but-null fields; EU-responsible only required outside the EU. */
    public List<String> missingFields(boolean euEstablished) {
        List<String> missing = new ArrayList<>();
        if (manufacturerName == null) missing.add("manufacturerName");
        if (manufacturerAddress == null) missing.add("manufacturerAddress");
        if (manufacturerEmail == null) missing.add("manufacturerEmail");
        if (!euEstablished) {
            if (euResponsibleName == null) missing.add("euResponsibleName");
            if (euResponsibleAddress == null) missing.add("euResponsibleAddress");
            if (euResponsibleEmail == null) missing.add("euResponsibleEmail");
        }
        return missing;
    }

    private static String pick(String own, String fallback) {
        String v = own != null && !own.isBlank() ? own : fallback;
        return v == null || v.isBlank() ? null : v;
    }
}
