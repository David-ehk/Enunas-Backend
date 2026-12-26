package com.enunas.backend.payout;

import com.enunas.backend.user.EmailService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
public class PayoutGenerationScheduler {

    private final PayoutService payoutService;
    private final EmailService emailService;
    private final String adminEmail;

    public PayoutGenerationScheduler(PayoutService payoutService, EmailService emailService,
                                     @Value("${admin.email}") String adminEmail) {
        this.payoutService = payoutService;
        this.emailService = emailService;
        this.adminEmail = adminEmail;
    }

    // The 1st of every month at 06:00 UTC — override via enunas.payout.generation-cron
    @Scheduled(cron = "${enunas.payout.generation-cron:0 0 6 1 * *}")
    public void runPayoutGeneration() {
        log.info("PayoutGenerationScheduler: starting monthly payout generation");
        String report;
        try {
            report = report(payoutService.runGeneration());
        } catch (Exception e) {
            log.error("PayoutGenerationScheduler: generation failed: {}", e.getMessage(), e);
            report = "Der Lauf ist mit einem Fehler abgebrochen (Details im Server-Log). "
                    + "Bitte die Auszahlungen im Dashboard prüfen.\n";
        }
        // Always sent: no mail on the 1st means that the run did not happen.
        try {
            emailService.sendPlainTextEmail(adminEmail, "Enunas: Monatlicher Auszahlungslauf", report);
        } catch (Exception e) {
            log.error("PayoutGenerationScheduler: admin mail failed: {}", e.getMessage(), e);
        }
    }

    /** Never names an error's text: a database error can hold the whole payout row with the IBAN. */
    private static String report(PayoutService.GenerationRun run) {
        return "Erstellte Auszahlungen: " + run.created().size() + "\n"
                + section("Übersprungen trotz Guthaben (Grund beheben, dann im Dashboard neu generieren)", run.skipped())
                + section("Gerade von einem parallelen Lauf erstellt", run.collided())
                + section("Fehler, keine Auszahlung erstellt (Details im Server-Log)", run.failed());
    }

    private static String section(String title, List<String> brands) {
        return brands.isEmpty() ? "" : "\n" + title + ":\n- " + String.join("\n- ", brands) + "\n";
    }
}
