package com.enunas.backend.business.entry;

import java.time.YearMonth;

public record EntryFilter(EntryType type, YearMonth from, YearMonth to, EntryCategory category, String supplier,
                          String channel, Boolean paidPrivately, boolean includeVoided) {}
