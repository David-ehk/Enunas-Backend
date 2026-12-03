package com.enunas.backend.business.report.dto;

import java.math.BigDecimal;

/** category is an EntryCategory name, or MOLLIE_FEES for the fees entered in the settlement input. */
public record CategoryAmount(String category, BigDecimal amount) {}
