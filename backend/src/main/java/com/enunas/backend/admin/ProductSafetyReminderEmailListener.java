package com.enunas.backend.admin;

import com.enunas.backend.user.EmailService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Slf4j
@Component
@RequiredArgsConstructor
public class ProductSafetyReminderEmailListener {

    private final EmailService emailService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onReminder(ProductSafetyReminderEvent e) {
        try {
            StringBuilder body = new StringBuilder("Hallo ").append(e.brandName()).append(",\n\n")
                    .append("für folgende Produkte fehlen Produktsicherheitsangaben (GPSR):\n\n");
            e.products().forEach(p -> body.append("- ").append(p.productName())
                    .append(": ").append(String.join(", ", p.missingFields())).append('\n'));
            body.append("\nBitte ergänze die Angaben bis zum ").append(e.deadline())
                    .append(".\n\nDein Enunas Team");
            emailService.sendPlainTextEmail(e.email(), "Produktsicherheitsangaben unvollständig", body.toString());
        } catch (Exception ex) {
            log.error("EMAIL_DELIVERY_FAILURE type=product-safety-reminder email={} reason={}",
                    e.email(), ex.getMessage());
        }
    }
}
