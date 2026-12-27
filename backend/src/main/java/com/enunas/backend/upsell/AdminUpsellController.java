package com.enunas.backend.upsell;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/upsell/settings")
@RequiredArgsConstructor
public class AdminUpsellController {

    public record SettingsDto(@NotNull Boolean enabled) {
    }

    private final UpsellSettings settings;

    @GetMapping
    public SettingsDto get() {
        return new SettingsDto(settings.enabled());
    }

    /** Off stops new offers at once; an offer a customer already has stays valid until its deadline. */
    @PutMapping
    public SettingsDto update(@Valid @RequestBody SettingsDto dto) {
        settings.setEnabled(dto.enabled());
        return dto;
    }
}
