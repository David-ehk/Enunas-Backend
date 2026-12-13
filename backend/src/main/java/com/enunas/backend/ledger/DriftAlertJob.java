package com.enunas.backend.ledger;

import com.enunas.backend.user.EmailService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.stream.Collectors;

/** ISS-0041: tells the admin when a brand's balances no longer match the ledger. */
@Component
public class DriftAlertJob {

    private final ReconciliationService reconciliationService;
    private final EmailService emailService;
    private final String adminEmail;

    public DriftAlertJob(ReconciliationService reconciliationService, EmailService emailService,
                         @Value("${admin.email}") String adminEmail) {
        this.reconciliationService = reconciliationService;
        this.emailService = emailService;
        this.adminEmail = adminEmail;
    }

    /** After the 02:00 payout release, so a bad release is reported the same night. */
    @Scheduled(cron = "${enunas.ledger.drift-check-cron:0 30 2 * * ?}")
    public void run() {
        String drifted = reconciliationService.checkAllBrands().stream()
                .filter(r -> !r.clean())
                .map(r -> "Brand %d: Abweichung %s EUR (Ledger %s, Guthaben %s)".formatted(
                        r.brandPartnerId(), r.drift(), r.ledgerNetOwed(), r.ecoNetOwed()))
                .collect(Collectors.joining("\n"));
        if (drifted.isEmpty()) return;
        emailService.sendPlainTextEmail(adminEmail, "Enunas: Ledger und Brand-Guthaben weichen ab",
                drifted + "\n\nVor der nächsten Auszahlung prüfen (GET /admin/reconciliation). "
                        + "Nicht per „rebuild“ reparieren.");
    }
}
