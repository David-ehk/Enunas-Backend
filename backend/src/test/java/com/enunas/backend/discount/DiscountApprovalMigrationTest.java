package com.enunas.backend.discount;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** V63 on codes that already exist: only the approval state is new, the brand's own values stay. */
@Testcontainers
class DiscountApprovalMigrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    @Test
    void existingCodes() throws Exception {
        migrateTo(MigrationVersion.fromVersion("62"));
        try (Connection c = connect(); Statement st = c.createStatement()) {
            st.execute("INSERT INTO users (id, email, password, role, enabled, admin_approved) VALUES " +
                    "(1, 'a@it.local', 'x', 'BRAND_PARTNER', true, true)");
            st.execute("INSERT INTO brand_partners (id, user_id, brand_name, slug, status, approved) VALUES " +
                    "(1, 1, 'Alpha', 'alpha', 'ACTIVE', true)");
            st.execute("INSERT INTO discount_codes (code, type, percent, brand_id, used_count, active) VALUES " +
                    "('BRANDON', 'BRAND', 0.1000, 1, 3, true), " +
                    "('BRANDOFF', 'BRAND', 0.1500, 1, 2, false), " +
                    "('ENUNAS', 'ADMIN', 0.0500, NULL, 7, true)");
        }

        migrateTo(MigrationVersion.LATEST);

        List<String> rows = new ArrayList<>();
        try (Connection c = connect(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                "SELECT code, approval_status, active, used_count, percent FROM discount_codes")) {
            while (rs.next()) {
                rows.add(rs.getString(1) + "|" + rs.getString(2) + "|" + rs.getBoolean(3) + "|"
                        + rs.getInt(4) + "|" + rs.getBigDecimal(5));
            }
        }
        assertThat(rows).containsExactlyInAnyOrder(
                "BRANDON|WAITING|true|3|0.1000",
                "BRANDOFF|WAITING|false|2|0.1500",
                "ENUNAS|APPROVED|true|7|0.0500");
    }

    private static void migrateTo(MigrationVersion target) {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .target(target)
                .load()
                .migrate();
    }

    private static Connection connect() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }
}
