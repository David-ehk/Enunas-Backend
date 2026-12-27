package com.enunas.backend.user;

import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.backoff.BackOffExecution;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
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

    @Test
    void attachmentsAreRealPdfParts() throws Exception {
        MimeMessage message = new MimeMessage((Session) null);
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenReturn(message);
        EmailService service = new EmailService(sender, new EmailTemplates());
        ReflectionTestUtils.setField(service, "fromEmail", "shop@enunas.com");
        ReflectionTestUtils.setField(service, "retryDelay", Duration.ofMillis(1));
        AtomicInteger sent = new AtomicInteger();
        String html = "<p>Hallo</p><img src=\"cid:logo-header.png\">";

        service.sendHtmlEmailReliably("order-confirmation", "EN-1", "a@b.de", "Betreff", html,
                List.of("test.pdf", "test2.pdf"), sent::incrementAndGet);

        assertThat(sent).as("reported as sent").hasValue(1);
        message.saveChanges();
        verify(sender).send(message);
        List<String> names = new ArrayList<>();
        Multipart parts = (Multipart) message.getContent();
        for (int i = 0; i < parts.getCount(); i++) {
            BodyPart part = parts.getBodyPart(i);
            if (part.getFileName() == null) continue;
            assertThat(part.isMimeType("application/pdf")).isTrue();
            assertThat(new String(part.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1)).startsWith("%PDF");
            names.add(part.getFileName());
        }
        assertThat(names).containsExactly("test.pdf", "test2.pdf");
        assertThat(part(message.getContent(), "text/html")).isEqualTo(html);
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        message.writeTo(raw);
        assertThat(raw.toString(StandardCharsets.ISO_8859_1)).contains("Content-ID: <logo-header.png>");
    }

    /** Terms and withdrawal instruction are a legal duty: better a marker in the log than a mail without them. */
    @Test
    void missingAttachment_sendsNoMail_andLeavesTheMarker(CapturedOutput log) {
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenAnswer(call -> new MimeMessage((Session) null));
        AtomicInteger sent = new AtomicInteger();
        AtomicInteger reported = new AtomicInteger();
        // Like the real sender: the attachment is read while the mail is written to the server.
        doAnswer(call -> {
            MimeMessage message = call.getArgument(0);
            try {
                message.saveChanges();
                message.writeTo(OutputStream.nullOutputStream());
            } catch (IOException e) {
                throw new MailSendException("writing failed", e);
            }
            return sent.incrementAndGet();
        }).when(sender).send(any(MimeMessage.class));
        EmailService service = new EmailService(sender, new EmailTemplates());
        ReflectionTestUtils.setField(service, "fromEmail", "shop@enunas.com");
        ReflectionTestUtils.setField(service, "retryDelay", Duration.ofMillis(1));

        service.sendHtmlEmailReliably("order-confirmation", "EN-1", "a@b.de", "Betreff", "<p>Hallo</p>",
                List.of("test.pdf", "missing.pdf"), reported::incrementAndGet);

        assertThat(sent).hasValue(0);
        assertThat(reported).as("reported as sent").hasValue(0);
        assertThat(log).contains("EMAIL_DELIVERY_FAILURE type=order-confirmation order=EN-1");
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
