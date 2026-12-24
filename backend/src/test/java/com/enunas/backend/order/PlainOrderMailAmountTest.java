package com.enunas.backend.order;

import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** The plain-text order mails name amounts the way the designed ones do. */
class PlainOrderMailAmountTest {

    private static final BigDecimal AMOUNT = new BigDecimal("1019.90");

    private final EmailService emailService = mock(EmailService.class);

    @Test
    void latePayment() {
        new LatePaymentRefundRequiredEmailListener(emailService).onLatePayment(new LatePaymentRefundRequiredEvent(
                "a@b.de", "EN-1", AMOUNT, "EUR", "Die Bestellung war bereits storniert."));

        assertThat(customerMail()).contains("Deine Zahlung über 1.019,90 € für die Bestellung EN-1");
    }

    @Test
    void cancelledItems() {
        new OrderItemsCancelledEmailListener(emailService).onItemsCancelled(new OrderItemsCancelledEvent(
                "a@b.de", "EN-1", "Marke", "marke@b.de", List.of("Hoodie"), AMOUNT, "EUR"));

        assertThat(customerMail()).contains("Wir erstatten dir 1.019,90 € auf dein ursprüngliches Zahlungsmittel.");
    }

    private String customerMail() {
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendPlainTextEmail(eq("a@b.de"), anyString(), body.capture());
        return body.getValue();
    }
}
