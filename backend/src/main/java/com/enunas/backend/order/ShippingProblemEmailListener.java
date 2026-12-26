package com.enunas.backend.order;

import com.enunas.backend.user.EmailService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Tells the Enunas team about a shipping problem. Best-effort: an SMTP failure is logged, the report is
 * already stored. Sent as plain text, so nothing in the brand's text can act as HTML.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ShippingProblemEmailListener {

    private final EmailService emailService;

    @Value("${admin.email}")
    private String adminEmail;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onShippingProblem(ShippingProblemReportedEvent event) {
        try {
            emailService.sendPlainTextEmail(adminEmail,
                    "Versandproblem gemeldet: Bestellung " + event.orderNumber(),
                    "Die Marke " + event.brandName() + " meldet ein Problem beim Versand der Bestellung "
                            + event.orderNumber() + ":\n\n" + event.description()
                            + "\n\nBitte melde dich bei der Marke. Sie kann die Bestellung weiterhin versenden.");
        } catch (Exception ex) {
            log.error("EMAIL_DELIVERY_FAILURE type=shipping-problem-admin order={} reason={}",
                    event.orderNumber(), ex.getMessage());
        }
    }
}
