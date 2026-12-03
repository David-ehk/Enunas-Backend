package com.enunas.backend.business.entry;

import java.math.BigDecimal;

public record VatResult(BigDecimal rate, BigDecimal vatAmount, BigDecimal countedAmount) {}
