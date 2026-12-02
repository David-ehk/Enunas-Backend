package com.enunas.backend.article.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class ConfirmMediaDto {

    @NotBlank
    private String key;
}
