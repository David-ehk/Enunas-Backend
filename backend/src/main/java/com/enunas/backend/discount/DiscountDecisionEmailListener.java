package com.enunas.backend.discount;

import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Map;

/** Tells a brand whether its discount code was approved. Best-effort, like the other brand mails. */
@Slf4j
@Component
@RequiredArgsConstructor
public class DiscountDecisionEmailListener {

    private final EmailService emailService;
    private final EmailTemplates templates;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDecision(DiscountDecisionEvent event) {
        try {
            if (event.rejectionReason() == null) {
                emailService.sendHtmlEmail(event.to(), "Dein Rabattcode " + event.code() + " ist freigegeben",
                        templates.render("discount-approved", Map.of("code", event.code())));
            } else {
                emailService.sendHtmlEmail(event.to(), "Dein Rabattcode " + event.code() + " wurde nicht freigegeben",
                        templates.render("discount-rejected",
                                Map.of("code", event.code(), "reason", event.rejectionReason())));
            }
        } catch (Exception ex) {
            // EMAIL_DELIVERY_FAILURE: stable marker for a log-based alert. The decision is saved and
            // visible in the brand portal; only the mail failed.
            log.error("EMAIL_DELIVERY_FAILURE type=discount-decision code={} reason={}", event.code(), ex.getMessage());
        }
    }
}
