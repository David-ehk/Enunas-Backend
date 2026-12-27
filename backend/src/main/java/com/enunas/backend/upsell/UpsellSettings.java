package com.enunas.backend.upsell;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** The admin's settings for the offer, the single row of {@code upsell_settings} (created by V68). */
@Component
@RequiredArgsConstructor
class UpsellSettings {

    /** {@code chancePercent}: how many of 100 paid orders get an offer while it is enabled. */
    record Values(boolean enabled, int chancePercent) {
    }

    private final JdbcTemplate jdbc;

    Values get() {
        return jdbc.queryForObject("SELECT enabled, chance_percent FROM upsell_settings WHERE id = 1",
                (row, n) -> new Values(row.getBoolean("enabled"), row.getInt("chance_percent")));
    }

    void save(Values values) {
        jdbc.update("UPDATE upsell_settings SET enabled = ?, chance_percent = ? WHERE id = 1",
                values.enabled(), values.chancePercent());
    }
}
