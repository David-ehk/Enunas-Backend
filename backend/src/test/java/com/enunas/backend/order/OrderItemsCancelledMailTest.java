package com.enunas.backend.order;

import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class OrderItemsCancelledMailTest {

    private static final OrderItemsCancelledEvent EVENT = new OrderItemsCancelledEvent("a@b.de", "EN-1",
            "Marke <X>", "marke@b.de", List.of("Hoodie <b> (Schwarz, M) × 2", "Cap (Rot, L) × 1"),
            new BigDecimal("1019.90"), "EUR");

    private final EmailService emailService = mock(EmailService.class);
    private final EmailTemplates templates = new EmailTemplates();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(templates, "frontendBaseUrl", "https://enunas.com");
    }

    @Test
    void customer_seesItemsBrandAndRefund() {
        send();

        assertThat(html("a@b.de", "Artikel aus Bestellung EN-1 storniert"))
                .contains("EN-1", "Hoodie &lt;b&gt; (Schwarz, M) &times; 2", "Cap (Rot, L) &times; 1", "Marke &lt;X&gt;", "1.019,90 &euro;",
                        "auf dein ursprüngliches Zahlungsmittel. Das dauert je nach Bank 5–10 Werktage.",
                        "Bestellung ansehen", "https://enunas.com/account?bestellung=EN-1")
                .doesNotContain("<b>", "<X>");
    }

    @Test
    void brand_isToldNotToShip() {
        send();

        assertThat(html("marke@b.de", "Stornierung: Bestellung EN-1"))
                .contains("Bitte NICHT versenden", "EN-1", "Hoodie &lt;b&gt; (Schwarz, M) &times; 2", "Cap (Rot, L) &times; 1",
                        "dem Kunden erstattet", "Marke &lt;X&gt;", "https://enunas.com/dashboard/vendor")
                .doesNotContain("<b>", "<X>", "ausschalten");
    }

    @Test
    void failedCustomerMail_doesNotStopTheBrandMail() {
        doThrow(new RuntimeException("smtp down")).when(emailService).sendHtmlEmail(eq("a@b.de"), anyString(), anyString());

        send();

        verify(emailService).sendHtmlEmail(eq("marke@b.de"), anyString(), anyString());
    }

    private void send() {
        new OrderItemsCancelledEmailListener(emailService, templates).onItemsCancelled(EVENT);
    }

    private String html(String to, String subject) {
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendHtmlEmail(eq(to), eq(subject), html.capture());
        return html.getValue();
    }
}
