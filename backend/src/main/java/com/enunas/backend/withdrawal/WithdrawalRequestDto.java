package com.enunas.backend.withdrawal;

import com.enunas.backend.validation.NoHtml;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

public record WithdrawalRequestDto(@NotBlank String orderNumber, @NotBlank @Email String email,
                                   @NotEmpty List<Long> itemIds, @Size(max = 1000) @NoHtml String note) {}
