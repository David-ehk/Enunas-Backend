package com.enunas.backend.common;

import java.util.Set;

public final class EuCountries {

    private static final Set<String> EU = Set.of(
            "AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI", "FR", "DE", "GR", "HU", "IE",
            "IT", "LV", "LT", "LU", "MT", "NL", "PL", "PT", "RO", "SK", "SI", "ES", "SE");

    private EuCountries() {}

    /** ISO 3166-1 alpha-2, case-insensitive. Null/blank is not EU. */
    public static boolean isEu(String code) {
        return code != null && EU.contains(code.trim().toUpperCase());
    }
}
