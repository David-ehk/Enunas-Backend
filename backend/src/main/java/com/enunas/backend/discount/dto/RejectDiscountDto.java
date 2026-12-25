package com.enunas.backend.discount.dto;

import com.enunas.backend.validation.NoHtml;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** The brand reads the reason. {@code version} as in {@link ApproveDiscountDto}. */
public record RejectDiscountDto(@NotNull Long version, @NotBlank @Size(max = 1000) @NoHtml String reason) {}
