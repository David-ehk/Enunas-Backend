package com.enunas.backend.order;

import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class OrderEmailImageTest {

    private static final String IMAGE = "https://bucket.example/products/1.jpg";

    private final EmailService emailService = mock(EmailService.class);
    private final EmailTemplates templates = new EmailTemplates();
    private final List<OrderItemLine> items =
            List.of(new OrderItemLine("Hoodie", "Schwarz", "M", 1, BigDecimal.TEN, IMAGE));

    OrderEmailImageTest() {
        ReflectionTestUtils.setField(templates, "frontendBaseUrl", "https://enunas.com");
    }

    @Test
    void orderConfirmationShowsTheProductImage() {
        new OrderConfirmationEmailListener(emailService, templates).onOrderConfirmed(new OrderConfirmationEvent(
                "a@b.de", "EN-1", items, BigDecimal.TEN, BigDecimal.ZERO, List.of(), null,
                BigDecimal.TEN, "EUR", "", "link"));

        assertImageSent();
    }

    @Test
    void shippingConfirmationShowsTheProductImage() {
        new ShipmentConfirmedEmailListener(emailService, templates).onShipmentConfirmed(new ShipmentConfirmedEvent(
                "a@b.de", "EN-1", "Marke", "DHL", "123", null, items, "link"));

        assertImageSent();
    }

    @Test
    void shippingPerBrandIsListedWithGermanAmounts() {
        new OrderConfirmationEmailListener(emailService, templates).onOrderConfirmed(new OrderConfirmationEvent(
                "a@b.de", "EN-1", items, BigDecimal.TEN, new BigDecimal("13.90"),
                List.of(new OrderConfirmationEvent.ShippingLine("Marke A", new BigDecimal("5.00"), "EUR"),
                        new OrderConfirmationEvent.ShippingLine("<b>Marke B</b>", new BigDecimal("8.90"), "EUR")),
                null, new BigDecimal("23.90"), "EUR", "", "link"));

        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendHtmlEmail(eq("a@b.de"), any(), html.capture());
        assertThat(html.getValue()).contains("Versand nach Marke", ">Marke A<", ">5,00 &euro;<",
                ">&lt;b&gt;Marke B&lt;/b&gt;<", ">8,90 &euro;<");
    }

    private void assertImageSent() {
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendHtmlEmail(eq("a@b.de"), any(), html.capture());
        assertThat(html.getValue()).contains("<img src=\"" + IMAGE + "\"");
    }
}
