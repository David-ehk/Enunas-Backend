package com.enunas.backend.payment.alert;

import com.enunas.backend.ledger.LedgerService;
import com.enunas.backend.ledger.NegativeBalanceAlert;
import com.enunas.backend.order.Order;
import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.ProviderReversal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentAlertChargebackTest {

    @Mock PaymentAlertRepository alertRepository;
    @Mock PaymentProvider paymentProvider;
    @Mock LedgerService ledgerService;
    @Mock NegativeBalanceAlert negativeBalanceAlert;
    @Mock Payment payment;
    @Mock Order order;

    PaymentAlertService service;

    @BeforeEach
    void setUp() {
        service = new PaymentAlertService(alertRepository, paymentProvider, ledgerService, negativeBalanceAlert);
        lenient().when(payment.getOrder()).thenReturn(order);
        lenient().when(payment.getTransactionId()).thenReturn("tr_1");
        lenient().when(order.getId()).thenReturn(1L);
        lenient().when(order.getOrderNumber()).thenReturn("EN-1");
        lenient().when(order.getTotal()).thenReturn(new BigDecimal("100.00"));
        lenient().when(ledgerService.brandIdsOf(order)).thenReturn(Set.of(5L));
        lenient().when(alertRepository.refundIdsToCheck(1L)).thenReturn(List.of());
    }

    private void reversal(ProviderReversal.Type type, String ref, String amount) {
        when(paymentProvider.listReversals("tr_1")).thenReturn(List.of(new ProviderReversal(type, ref, new BigDecimal(amount))));
    }

    private PaymentAlert savedAlert() {
        ArgumentCaptor<PaymentAlert> c = ArgumentCaptor.forClass(PaymentAlert.class);
        verify(alertRepository).save(c.capture());
        return c.getValue();
    }

    @Test
    void newChargebackOnCleanOrderIsBookedAgainstBrand() {
        reversal(ProviderReversal.Type.CHARGEBACK, "chb_1", "40.00");
        service.detect(payment);
        verify(ledgerService).recordRefund(order, new BigDecimal("40.00"), "chb_1");
        assertThat(savedAlert().getBookingStatus()).isEqualTo(PaymentAlert.BookingStatus.BOOKED);
        assertThat(savedAlert().getBookingNote()).isNull();
    }

    @Test
    void chargebackOnOrderWithEarlierRefundIsOnlyFlagged() {
        reversal(ProviderReversal.Type.CHARGEBACK, "chb_1", "40.00");
        when(ledgerService.hasRefunds(1L)).thenReturn(true);
        service.detect(payment);
        verify(ledgerService, never()).recordRefund(any(), any(), anyString());
        verifyNoInteractions(negativeBalanceAlert);
        assertThat(savedAlert().getBookingStatus()).isEqualTo(PaymentAlert.BookingStatus.SKIPPED_PRIOR_REFUNDS);
    }

    @Test
    void chargebackAlreadyBookedButAlertMissing_isNotedAsBooked() {
        reversal(ProviderReversal.Type.CHARGEBACK, "chb_1", "40.00");
        when(ledgerService.isRefundAlreadyRecorded("chb_1")).thenReturn(true);
        service.detect(payment);
        verify(ledgerService, never()).recordRefund(any(), any(), anyString());
        assertThat(savedAlert().getBookingStatus()).isEqualTo(PaymentAlert.BookingStatus.BOOKED);
        verify(negativeBalanceAlert).check(Set.of(5L), "dem Chargeback chb_1 (Bestellung EN-1)");
    }

    @Test
    void chargebackBookingFailureStillSavesAlert() {
        reversal(ProviderReversal.Type.CHARGEBACK, "chb_1", "40.00");
        doThrow(new IllegalStateException("kaputt")).when(ledgerService).recordRefund(any(), any(), anyString());
        service.detect(payment);
        PaymentAlert alert = savedAlert();
        assertThat(alert.getBookingStatus()).isEqualTo(PaymentAlert.BookingStatus.FAILED);
        assertThat(alert.getBookingNote()).isEqualTo("kaputt");
        verifyNoInteractions(negativeBalanceAlert);
    }

    @Test
    void chargebackAboveOrderTotalIsCappedAtFullOrder() {
        reversal(ProviderReversal.Type.CHARGEBACK, "chb_1", "105.00");
        service.detect(payment);
        verify(ledgerService).recordRefund(order, new BigDecimal("100.00"), "chb_1");
    }

    @Test
    void detectTwiceBooksOnce() {
        reversal(ProviderReversal.Type.CHARGEBACK, "chb_1", "40.00");
        when(alertRepository.existsByProviderReference("chb_1")).thenReturn(false, true);
        service.detect(payment);
        service.detect(payment);
        verify(ledgerService, times(1)).recordRefund(any(), any(), anyString());
        verify(alertRepository, times(1)).save(any());
    }

    @Test
    void bookedChargebackChecksNegativeBalanceOfOrderBrands() {
        reversal(ProviderReversal.Type.CHARGEBACK, "chb_1", "40.00");
        service.detect(payment);
        verify(negativeBalanceAlert, times(1)).check(Set.of(5L), "dem Chargeback chb_1 (Bestellung EN-1)");
    }

    @Test
    void externalRefundStillOnlyAlerts() {
        reversal(ProviderReversal.Type.REFUND, "re_1", "40.00");
        service.detect(payment);
        verifyNoInteractions(ledgerService, negativeBalanceAlert);
        PaymentAlert alert = savedAlert();
        assertThat(alert.getBookingStatus()).isNull();
        assertThat(alert.getBookingNote()).isNull();
    }
}
