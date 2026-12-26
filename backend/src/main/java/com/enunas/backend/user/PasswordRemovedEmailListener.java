package com.enunas.backend.user;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Map;

/** Tells the customer that the old password is gone. Best-effort: a mail failure never stops the login. */
@Slf4j
@Component
@RequiredArgsConstructor
public class PasswordRemovedEmailListener {

    private final EmailService emailService;
    private final EmailTemplates templates;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPasswordRemoved(PasswordRemovedEvent event) {
        try {
            emailService.sendHtmlEmail(event.email(), "Dein Enunas-Konto ist jetzt mit Google verbunden",
                    templates.render("password-removed", Map.of()));
        } catch (Exception ex) {
            // EMAIL_DELIVERY_FAILURE — stable marker for a log-based alert.
            log.error("EMAIL_DELIVERY_FAILURE type=password-removed email={} reason={}",
                    event.email(), ex.getMessage());
        }
    }
}
