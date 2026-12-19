package com.enunas.backend.business;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.springframework.http.HttpEntity;

import java.time.LocalDateTime;

public abstract class AbstractBusinessIntegrationTest extends AbstractDiscountIntegrationTest {

    @AfterEach
    void cleanBusinessTables() {
        jdbc.execute("TRUNCATE TABLE business_entry_history, business_entries, recurring_costs, "
                + "excluded_order_log, excluded_orders RESTART IDENTITY CASCADE");
    }

    /** Admin-authenticated request entity; seeds the admin on first use. */
    protected HttpEntity<?> admin(Object body) {
        if (userRepository.findByEmail("admin@it.local").isEmpty()) seedAdmin();
        return new HttpEntity<>(body, auth(login("admin@it.local", "Admin123!")));
    }

    /** Moves all ledger rows of an order to the given UTC time. */
    protected void backdateLedger(long orderId, LocalDateTime utc) {
        updateLedger("UPDATE ledger_entries SET created_at = ? WHERE order_id = ?", utc, orderId);
    }
}
