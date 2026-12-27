package com.enunas.backend.order.integration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/** V67 on a database that the old version was still writing to: open claims and old alerts stay usable. */
@Testcontainers
class RefundClaimMigrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    @Test
    void v67_keepsOpenClaimsAndOldAlertsUsable() throws Exception {
        migrateTo("66");
        try (Connection c = connect(); Statement st = c.createStatement()) {
            st.execute("INSERT INTO users (id, email, password, role, enabled, admin_approved) "
                    + "VALUES (4, 'buyer@it.local', 'x', 'CUSTOMER', true, true)");
            st.execute("INSERT INTO orders (id, order_number, buyer_id, status, subtotal, shipping_total, total, "
                    + "currency, cancel_claimed_at, created_at, updated_at) VALUES "
                    + "(1, 'ENS-1', 4, 'PAID', 100.00, 5.00, 105.00, 'EUR', now(), now(), now()), "
                    + "(2, 'ENS-2', 4, 'PAID', 100.00, 5.00, 105.00, 'EUR', NULL, now(), now())");
            st.execute("UPDATE orders SET refund_transaction_id = 're_order' WHERE id = 1");
            st.execute("INSERT INTO payments (order_id, transaction_id, status, amount, currency, created_at) VALUES "
                    + "(2, 'tr_2', 'PAID', 105.00, 'EUR', now())");
            st.execute("INSERT INTO payment_alerts (order_id, type, provider_reference, amount, detected_at, booking_note) "
                    + "VALUES (1, 'ITEM_REFUND_FAILED', 're_order', 1, now(), NULL), "
                    + "(1, 'ITEM_REFUND_FAILED', 're_item', 1, now(), NULL), "
                    + "(1, 'ITEM_REFUND_FAILED', 'tr_1', 1, now(), 'Ergebnis unklar'), "
                    + "(2, 'ITEM_REFUND_FAILED', 'tr_2', 1, now(), NULL), "
                    + "(2, 'CHARGEBACK', 'chb_1', 1, now(), 'note')");
        }

        migrateTo("67");

        assertThat(rows("SELECT order_number, cancel_claim_key FROM orders"))
                .containsEntry("ENS-1", "order-cancel-ENS-1").containsEntry("ENS-2", null);
        assertThat(rows("SELECT provider_reference, type FROM payment_alerts"))
                .containsEntry("re_order", "ORDER_REFUND_FAILED").containsEntry("re_item", "ITEM_REFUND_FAILED")
                .containsEntry("tr_1", "REFUND_UNCLEAR").containsEntry("tr_2", "ORDER_REFUND_FAILED")
                .containsEntry("chb_1", "CHARGEBACK");
    }

    private static void migrateTo(String version) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration").target(version).load().migrate();
    }

    private static Connection connect() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static Map<String, String> rows(String twoColumns) throws Exception {
        Map<String, String> rows = new TreeMap<>();
        try (Connection c = connect(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(twoColumns)) {
            while (rs.next()) rows.put(rs.getString(1), rs.getString(2));
        }
        return rows;
    }
}
