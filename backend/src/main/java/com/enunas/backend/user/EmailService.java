package com.enunas.backend.user;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class EmailService {

    // Images in the HTML are referenced as src="cid:<file>" and shipped inline from
    // resources/email/images/ — Gmail strips data: URIs and we host no public image path, so inline
    // parts are the one option that renders everywhere.
    private static final Pattern CID = Pattern.compile("src=\"cid:([^\"]+)\"");

    // Replies go to the team inbox, whatever the (possibly no-reply) From address is.
    private static final String REPLY_TO = "info@enunas.com";

    private final JavaMailSender mailSender;
    private final EmailTemplates templates;

    // Deliberately NOT spring.mail.username: that's the SMTP AUTH identity, which is a different
    // concept from the sender address — they were coincidentally the same string under Gmail, but
    // Resend's SMTP auth username is the literal string "resend", not an address. No default here:
    // a wrong-but-present from-address would fail silently at every provider that checks sender
    // domain verification, which is worse than refusing to start.
    @Value("${enunas.mail.from-address}")
    private String fromEmail;

    @Value("${enunas.mail.retry-delay}")
    private Duration retryDelay;

    // verificationCode/code are server-generated 6-digit strings (see BrandPartnerService /
    // AuthenticationService) — never user input; the renderer HTML-escapes them regardless.
    public void sendVerificationEmail(String to, String verificationCode) {
        sendHtmlEmail(to, "Enunas – E-Mail-Adresse bestätigen",
                templates.render("email-verification", Map.of("code", verificationCode)));
    }

    public void sendHtmlEmail(String to, String subject, String htmlContent) {
        sendHtmlEmail(to, subject, htmlContent, List.of());
    }

    /**
     * Important mails: sent in the background and tried again. Attachments: files below resources/email/attachments/.
     * {@code afterSent} runs once the mail server has taken the mail, and never when it did not.
     */
    @Async
    public void sendHtmlEmailReliably(String type, String reference, String to, String subject, String html,
                                      List<String> attachments, Runnable afterSent) {
        if (retry(type, reference, () -> sendHtmlEmail(to, subject, html, attachments))) afterSent.run();
    }

    private void sendHtmlEmail(String to, String subject, String htmlContent, List<String> attachments) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(fromEmail);
            helper.setReplyTo(REPLY_TO);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(PlainText.of(htmlContent), htmlContent);
            Set<String> images = new LinkedHashSet<>();
            Matcher m = CID.matcher(htmlContent);
            while (m.find()) {
                images.add(m.group(1));
            }
            for (String image : images) {
                helper.addInline(image, new ClassPathResource("email/images/" + image));
            }
            for (String name : attachments) {
                helper.addAttachment(name, new ClassPathResource("email/attachments/" + name));
            }
            mailSender.send(message);
            log.info("✅ Email sent to: {}", to);
        } catch (MessagingException e) {
            log.error("❌ Failed to send email to {}: {}", to, e.getMessage());
            throw new RuntimeException("Failed to send email", e);
        }
    }

    // The welcome design is deliberately impersonal (no first name is collected at signup), so
    // `name` is unused. Kept in the signature so callers/tests that already pass one don't change.
    public void sendWelcomeEmail(String to, String name) {
        sendHtmlEmail(to, "Willkommen bei Enunas", templates.render("welcome", Map.of()));
    }

    public void sendPendingApprovalEmail(String to) {
        sendHtmlEmail(to, "Enunas – Bewerbung wird geprüft", templates.render("brand-pending-approval", Map.of()));
    }

    public void sendAccountApprovedEmail(String to) {
        sendHtmlEmail(to, "Enunas – Dein Account ist freigeschaltet", templates.render("brand-approved", Map.of()));
    }

    public void sendPlainTextEmail(String to, String subject, String content) {
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(fromEmail);
            message.setReplyTo(REPLY_TO);
            message.setTo(to);
            message.setSubject(subject);
            message.setText(content);
            mailSender.send(message);
            log.info("✅ Plain text email sent to: {}", to);
        } catch (Exception e) {
            log.error("❌ Failed to send plain text email to {}: {}", to, e.getMessage());
            throw new RuntimeException("Failed to send email", e);
        }
    }

    /**
     * Sends in the background and tries again for some minutes, so a short mail outage does not swallow
     * the mail. Call it from another bean: a call with {@code this.} would not be asynchronous.
     */
    @Async
    public void sendPlainTextEmailReliably(String type, String reference, String to, String subject, String content) {
        retry(type, reference, () -> sendPlainTextEmail(to, subject, content));
    }

    /** @return false when every attempt failed */
    private boolean retry(String type, String reference, Runnable send) {
        try {
            new RetryTemplate(retryPolicy(retryDelay)).invoke(send);
            return true;
        } catch (Exception e) {
            // EMAIL_DELIVERY_FAILURE — stable marker for a log-based alert.
            log.error("EMAIL_DELIVERY_FAILURE type={} order={} reason={}", type, reference, e.getMessage());
            return false;
        }
    }

    static RetryPolicy retryPolicy(Duration firstDelay) {
        return RetryPolicy.builder().maxRetries(5).delay(firstDelay).multiplier(3)
                .maxDelay(Duration.ofMinutes(3)).build();
    }

    public void sendPasswordResetEmail(String to, String code) {
        sendHtmlEmail(to, "Enunas – Passwort zurücksetzen", templates.render("password-reset", Map.of("code", code)));
    }
}
