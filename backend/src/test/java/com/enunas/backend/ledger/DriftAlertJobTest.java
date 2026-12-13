package com.enunas.backend.ledger;

import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class DriftAlertJobTest {

    private final ReconciliationService reconciliation = mock(ReconciliationService.class);
    private final EmailService email = mock(EmailService.class);
    private final DriftAlertJob job = new DriftAlertJob(reconciliation, email, "admin@example.test");

    private static ReconciliationService.DriftReport report(long brandId, String drift) {
        BigDecimal d = new BigDecimal(drift);
        return new ReconciliationService.DriftReport(brandId, BigDecimal.ZERO, d, d, d.signum() == 0);
    }

    @Test
    void driftedBrand_mailsAdminOnlyThatBrand() {
        when(reconciliation.checkAllBrands()).thenReturn(List.of(report(3, "0.00"), report(7, "97.58")));

        job.run();

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(email).sendPlainTextEmail(eq("admin@example.test"), anyString(), body.capture());
        assertThat(body.getValue()).contains("Brand 7", "97.58").doesNotContain("Brand 3");
    }

    @Test
    void cleanLedger_sendsNothing() {
        when(reconciliation.checkAllBrands()).thenReturn(List.of(report(3, "0.00")));

        job.run();

        verifyNoInteractions(email);
    }
}
