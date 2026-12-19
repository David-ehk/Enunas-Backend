package com.enunas.backend.ledger;

import com.enunas.backend.brandpartner.brandeconomics.BrandEconomics;
import com.enunas.backend.brandpartner.brandeconomics.BrandEconomicsRepository;
import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NegativeBalanceAlertTest {

    @Mock BrandEconomicsRepository economicsRepository;
    @Mock EmailService emailService;

    private NegativeBalanceAlert alert() {
        return new NegativeBalanceAlert(economicsRepository, emailService, "admin@enunas.test");
    }

    private void debt(String owed) {
        when(economicsRepository.findByBrandPartner_Id(5L))
                .thenReturn(Optional.of(BrandEconomics.builder().pendingBalance(BigDecimal.ZERO)
                        .outstandingDebt(new BigDecimal(owed)).build()));
    }

    @Test
    void outstandingDebtEmailsAdmin() {
        debt("3.00");
        alert().check(List.of(5L), "dem Chargeback chb_1 (Bestellung EN-1)");
        verify(emailService, times(1)).sendPlainTextEmail(eq("admin@enunas.test"),
                eq("Enunas: Chargeback – Brand-Guthaben negativ"),
                eq("Brand 5 schuldet Enunas nach dem Chargeback chb_1 (Bestellung EN-1) noch 3.00 EUR."));
    }

    @Test
    void zeroDebtSendsNoEmail() {
        debt("0.00");
        alert().check(List.of(5L), "x");
        verifyNoInteractions(emailService);
    }

    @Test
    void mailFailureIsSwallowed() {
        debt("3.00");
        doThrow(new IllegalStateException("smtp")).when(emailService).sendPlainTextEmail(anyString(), anyString(), anyString());
        assertThatCode(() -> alert().check(List.of(5L), "x")).doesNotThrowAnyException();
    }
}
