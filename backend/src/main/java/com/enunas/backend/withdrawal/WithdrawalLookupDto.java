package com.enunas.backend.withdrawal;

import java.util.List;

public record WithdrawalLookupDto(String orderNumber, List<WithdrawalItemDto> items) {}
