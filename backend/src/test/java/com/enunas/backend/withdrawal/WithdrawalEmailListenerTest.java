package com.enunas.backend.withdrawal;

import com.enunas.backend.user.EmailService;
import com.enunas.backend.withdrawal.WithdrawalItemDto.Status;
import com.enunas.backend.withdrawal.WithdrawalReceivedEvent.Line;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

class WithdrawalEmailListenerTest {

    @Test
    void brandWithoutEmail_isSkipped_customerAndAdminMailsStillGoOut() {
        EmailService email = mock(EmailService.class);
        WithdrawalEmailListener listener = new WithdrawalEmailListener(email);
        ReflectionTestUtils.setField(listener, "adminEmail", "admin@x.de");

        listener.onWithdrawalReceived(new WithdrawalReceivedEvent("c@x.de", "N-1", Instant.now(),
                List.of(new Line("Hemd", "BrandA", null, Status.NOT_SHIPPED))));

        verify(email).sendPlainTextEmail(eq("c@x.de"), eq("Eingangsbestätigung deines Widerrufs"), anyString());
        verify(email).sendPlainTextEmail(eq("admin@x.de"), eq("Widerruf eingegangen: Bestellung N-1"), anyString());
        verifyNoMoreInteractions(email);
    }
}
