package com.enunas.backend.order.integration;

import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** ISS-0041: a ledger row's total must equal commission net + commission VAT + brand payout. */
class LedgerSumConstraintIntegrationTest extends AbstractItemCancellationIntegrationTest {

    @MockitoBean EmailService emailService;

    @Test
    void rowWhoseAmountsDoNotAddUp_isRejectedByTheDatabase() {
        Fixture f = paidTwoBrandOrder(null);

        assertThatThrownBy(() -> updateLedger(
                "UPDATE ledger_entries SET total_amount = total_amount + 0.01 "
                        + "WHERE order_id = ? AND commission_net IS NOT NULL", f.orderId()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_ledger_amounts_add_up");
    }
}
