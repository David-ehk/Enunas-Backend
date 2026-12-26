package com.enunas.backend.user.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** The real EmailService bean with its async proxy; only the mail server is replaced. */
@ExtendWith(OutputCaptureExtension.class)
class ReliableMailIntegrationTest extends AbstractDiscountIntegrationTest {

    @MockitoBean private JavaMailSender sender;
    @Autowired private EmailService emailService;

    @Test
    void failedMail_isSentByALaterAttempt(CapturedOutput log) {
        MailSendException down = new MailSendException("mail server down");
        doThrow(down).doThrow(down).doNothing().when(sender).send(any(SimpleMailMessage.class));

        send("later@it.local");

        await().atMost(5, TimeUnit.SECONDS).until(() -> log.getAll().contains("email sent to: later@it.local"));
        verify(sender, times(3)).send(any(SimpleMailMessage.class));
        assertThat(log.getAll()).doesNotContain("EMAIL_DELIVERY_FAILURE");
    }

    @Test
    void givesUp_andLeavesTheMarkerOnce(CapturedOutput log) {
        doThrow(new MailSendException("mail server down")).when(sender).send(any(SimpleMailMessage.class));

        send("never@it.local");

        String marker = "EMAIL_DELIVERY_FAILURE type=withdrawal-customer order=N-1";
        await().atMost(5, TimeUnit.SECONDS).until(() -> log.getAll().contains(marker));
        verify(sender, times(6)).send(any(SimpleMailMessage.class));
        assertThat(log.getAll()).containsOnlyOnce(marker).containsOnlyOnce("EMAIL_DELIVERY_FAILURE");
    }

    @Test
    void callerDoesNotWaitForTheMailServer() {
        CountDownLatch mailServer = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        doAnswer(i -> {
            boolean opened = mailServer.await(10, TimeUnit.SECONDS);
            if (opened) done.countDown();
            return null;
        }).when(sender).send(any(SimpleMailMessage.class));

        send("slow@it.local");

        assertThat(done.getCount()).as("the call returned before the mail server answered").isEqualTo(1);
        mailServer.countDown();
        verify(sender, timeout(5000)).send(any(SimpleMailMessage.class));
        await().atMost(5, TimeUnit.SECONDS).until(() -> done.getCount() == 0);
    }

    private void send(String to) {
        emailService.sendPlainTextEmailReliably("withdrawal-customer", "N-1", to, "Betreff", "Text");
    }
}
