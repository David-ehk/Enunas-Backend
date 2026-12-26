package com.enunas.backend.withdrawal;

import java.util.List;

public record WithdrawalLookupDto(String orderNumber, String customerName, List<WithdrawalItemDto> items) {}
