package com.enunas.backend.upsell;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** The admin's on/off switch, the single row of {@code upsell_settings}. No row counts as off. */
@Component
@RequiredArgsConstructor
class UpsellSettings {

    private final JdbcTemplate jdbc;

    boolean enabled() {
        return jdbc.queryForList("SELECT enabled FROM upsell_settings WHERE id = 1", Boolean.class).contains(true);
    }

    void setEnabled(boolean enabled) {
        jdbc.update("INSERT INTO upsell_settings (id, enabled) VALUES (1, ?) "
                + "ON CONFLICT (id) DO UPDATE SET enabled = EXCLUDED.enabled", enabled);
    }
}
