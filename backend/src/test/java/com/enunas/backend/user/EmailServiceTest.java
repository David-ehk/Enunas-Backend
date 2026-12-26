package com.enunas.backend.user;

import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.backoff.BackOffExecution;

import java.time.Duration;
import java.util.Map;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EmailServiceTest {

    @Test
    void designedMailAlsoCarriesItsTextWithoutHtml() throws Exception {
        MimeMessage message = new MimeMessage((Session) null);
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenReturn(message);
        EmailTemplates templates = new EmailTemplates();
        ReflectionTestUtils.setField(templates, "frontendBaseUrl", "https://enunas.com");
        EmailService service = new EmailService(sender, templates);
        ReflectionTestUtils.setField(service, "fromEmail", "shop@enunas.com");
        String html = templates.render("order-cancelled", Map.of("orderNumber", "EN-1",
                "infoHtml", EmailTemplates.row("Grund", "Auf deinen Wunsch", false)
                        + EmailTemplates.row("Erstattung", "19,90 €", true),
                "refundNoteHtml", EmailTemplates.paragraph("Dauer < 10 Werktage.")));

        service.sendHtmlEmail("a@b.de", "Storniert", html);

        message.saveChanges();
        assertThat(part(message.getContent(), "text/html")).isEqualTo(html);
        assertThat(part(message.getContent(), "text/plain")).startsWith("""
                Deine Bestellung wurde storniert.

                Wir haben Bestellung EN-1 storniert.

                Grund: Auf deinen Wunsch
                Erstattung: 19,90 €

                Dauer < 10 Werktage.

                Bestellung ansehen: https://enunas.com/account?bestellung=EN-1

                Fragen? Schreib uns an info@enunas.com – wir melden uns innerhalb eines Werktags.
                Viele Grüße
                Dein Enunas Team
                """);
    }

    @Test
    void retriesForSomeMinutes() {
        BackOffExecution waits = EmailService.retryPolicy(Duration.ofSeconds(10)).getBackOff().start();

        assertThat(LongStream.generate(waits::nextBackOff).limit(6))
                .containsExactly(10_000L, 30_000L, 90_000L, 180_000L, 180_000L, BackOffExecution.STOP);
    }

    /** The first part of that type, searched through the nested multiparts; null when there is none. */
    private static String part(Object content, String type) throws Exception {
        if (content instanceof Multipart parts) {
            for (int i = 0; i < parts.getCount(); i++) {
                BodyPart part = parts.getBodyPart(i);
                String found = part.isMimeType(type) ? (String) part.getContent() : part(part.getContent(), type);
                if (found != null) return found;
            }
        }
        return null;
    }
}
