package com.enunas.backend.withdrawal;

import jakarta.validation.constraints.NotEmpty;

import java.util.Set;

/** The items the admin chose. {@code withoutBrandAnswer}: refund although the brand has not answered yet. */
public record WithdrawalRefundRequestDto(@NotEmpty Set<Long> itemIds, boolean withoutBrandAnswer) {}
