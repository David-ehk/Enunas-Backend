package com.enunas.backend.user;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Map;

/**
 * Confirms an account erasure to the address the account used to have. Best-effort and
 * AFTER_COMMIT, same contract as every other listener here: the erasure is already durable and
 * irreversible, so an SMTP failure must not roll it back — there would be nothing to roll back
 * to. A failure here means the customer was not told; it does not mean their data survived.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AccountErasedEmailListener {

    private final EmailService emailService;
    private final EmailTemplates templates;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAccountErased(AccountErasedEvent event) {
        try {
            emailService.sendHtmlEmail(
                    event.formerEmail(),
                    "Dein Enunas-Konto wurde gelöscht",
                    templates.render("account-erased", Map.of()));
            log.info("Account erasure confirmation sent");
        } catch (Exception ex) {
            // EMAIL_DELIVERY_FAILURE — stable marker for a log-based alert. Deliberately without
            // the address: it belongs to an account we have just been asked to erase.
            log.error("EMAIL_DELIVERY_FAILURE type=account-erased reason={}", ex.getMessage());
        }
    }
}
