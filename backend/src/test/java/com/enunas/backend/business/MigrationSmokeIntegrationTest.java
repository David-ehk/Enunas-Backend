package com.enunas.backend.business;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MigrationSmokeIntegrationTest extends AbstractBusinessIntegrationTest {

    @Test
    void businessTablesExist() {
        for (String t : new String[] {"business_entries", "business_entry_history", "recurring_costs",
                "excluded_orders", "excluded_order_log"}) {
            assertThat(jdbc.queryForObject("SELECT to_regclass('" + t + "') IS NOT NULL", Boolean.class))
                    .as(t).isTrue();
        }
    }
}
