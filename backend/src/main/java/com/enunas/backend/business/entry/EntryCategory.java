package com.enunas.backend.business.entry;

public enum EntryCategory {
    // cost
    HOSTING, SOFTWARE, ADS, CREATORS, EQUIPMENT, WRITE_OFF,
    // shared
    OTHER,
    // income
    BRAND_CONTRIBUTION, GRANT, ASSET_SALE;

    public boolean allowedFor(EntryType t) {
        return switch (this) {
            case BRAND_CONTRIBUTION, GRANT, ASSET_SALE -> t == EntryType.INCOME;
            case OTHER -> true;
            default -> t == EntryType.COST;
        };
    }
}
