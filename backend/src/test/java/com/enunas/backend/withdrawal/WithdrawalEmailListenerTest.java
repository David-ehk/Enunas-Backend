package com.enunas.backend.withdrawal;

import com.enunas.backend.user.EmailService;
import com.enunas.backend.withdrawal.WithdrawalItemDto.Status;
import com.enunas.backend.withdrawal.WithdrawalReceivedEvent.Line;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@ExtendWith(OutputCaptureExtension.class)
class WithdrawalEmailListenerTest {

    @Test
    void brandWithoutEmail_isSkipped_customerAndAdminMailsStillGoOut() {
        EmailService email = mock(EmailService.class);
        WithdrawalEmailListener listener = new WithdrawalEmailListener(email);
        ReflectionTestUtils.setField(listener, "adminEmail", "admin@x.de");

        listener.onWithdrawalReceived(new WithdrawalReceivedEvent("c@x.de", "John Doe", "N-1", Instant.now(),
                null, List.of(new Line("Hemd", "BrandA", null, Status.NOT_SHIPPED, null, false))));

        verify(email).sendPlainTextEmailReliably(eq("withdrawal-customer"), eq("N-1"), eq("c@x.de"),
                eq("Eingangsbestätigung deines Widerrufs"), anyString());
        verify(email).sendPlainTextEmail(eq("admin@x.de"), eq("Widerruf eingegangen: Bestellung N-1"), anyString());
        verifyNoMoreInteractions(email);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void noNote_noName_leaveNoEmptyLines(String note) {
        EmailService email = mock(EmailService.class);

        new WithdrawalEmailListener(email).onWithdrawalReceived(new WithdrawalReceivedEvent("c@x.de", null, "N-1",
                Instant.now(), note, List.of(new Line("Hemd", "BrandA", null, Status.DELIVERED, "Weg 1", true))));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(email).sendPlainTextEmailReliably(any(), any(), any(), any(), body.capture());
        assertThat(body.getValue()).contains("erhalten.\n\nE-Mail: c@x.de\n\nBetroffene").endsWith("Weg 1")
                .doesNotContain("null", "Anmerkung", "Name:");
    }

    /** The shared pool refuses work, for example while the server stops. */
    @Test
    void receiptCannotBeQueued_brandAndAdminMailsStillGoOut(CapturedOutput log) {
        EmailService email = mock(EmailService.class);
        doThrow(new TaskRejectedException("pool is closed")).when(email)
                .sendPlainTextEmailReliably(any(), any(), any(), any(), any());
        WithdrawalEmailListener listener = new WithdrawalEmailListener(email);
        ReflectionTestUtils.setField(listener, "adminEmail", "admin@x.de");

        listener.onWithdrawalReceived(new WithdrawalReceivedEvent("c@x.de", "John Doe", "N-1", Instant.now(), null,
                List.of(new Line("Hemd", "BrandA", "brand@x.de", Status.DELIVERED, "Weg 1", true))));

        verify(email).sendPlainTextEmail(eq("brand@x.de"), eq("Widerruf zu Bestellung N-1"), anyString());
        verify(email).sendPlainTextEmail(eq("admin@x.de"), eq("Widerruf eingegangen: Bestellung N-1"), anyString());
        assertThat(log.getAll()).containsOnlyOnce("EMAIL_DELIVERY_FAILURE type=withdrawal-customer order=N-1");
    }
}
