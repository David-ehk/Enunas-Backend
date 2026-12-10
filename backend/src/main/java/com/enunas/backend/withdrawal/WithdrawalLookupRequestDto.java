package com.enunas.backend.withdrawal;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

public record WithdrawalLookupRequestDto(@NotBlank String orderNumber, @NotBlank @Email String email) {}
