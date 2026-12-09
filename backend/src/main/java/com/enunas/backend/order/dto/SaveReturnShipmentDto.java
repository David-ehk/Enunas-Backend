package com.enunas.backend.order.dto;

import com.enunas.backend.validation.NoHtml;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record SaveReturnShipmentDto(
        @NotBlank @Size(max = 64) @NoHtml String carrier,
        @NotBlank @Size(max = 64) @NoHtml String trackingNumber,
        @DecimalMin(value = "0.00", inclusive = false) @DecimalMax("100.00") @Digits(integer = 3, fraction = 2)
        BigDecimal postageCost) {}
