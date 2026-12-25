package com.enunas.backend.discount.dto;

import jakarta.validation.constraints.NotNull;

/** {@code version} is that of the code the admin has seen; a newer one refuses the decision. */
public record ApproveDiscountDto(@NotNull Long version) {}
