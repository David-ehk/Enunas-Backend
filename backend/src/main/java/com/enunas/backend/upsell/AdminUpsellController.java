package com.enunas.backend.upsell;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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

    /** {@code chancePercent}: how many of 100 paid orders get an offer. */
    public record SettingsDto(@NotNull Boolean enabled, @NotNull @Min(1) @Max(100) Integer chancePercent) {
    }

    private final UpsellSettings settings;

    @GetMapping
    public SettingsDto get() {
        UpsellSettings.Values values = settings.get();
        return new SettingsDto(values.enabled(), values.chancePercent());
    }

    /** Applies to new offers at once; an offer a customer already has stays valid until its deadline. */
    @PutMapping
    public SettingsDto update(@Valid @RequestBody SettingsDto dto) {
        settings.save(new UpsellSettings.Values(dto.enabled(), dto.chancePercent()));
        return dto;
    }
}
