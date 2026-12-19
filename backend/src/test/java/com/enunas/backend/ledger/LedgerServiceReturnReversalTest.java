package com.enunas.backend.ledger;

import com.enunas.backend.brandpartner.brandeconomics.BrandEconomics;
import com.enunas.backend.brandpartner.brandeconomics.BrandEconomicsRepository;
import com.enunas.backend.order.Order;
import com.enunas.backend.order.RefundQuote;
import com.enunas.backend.order.RefundQuote.LineInput;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LedgerServiceReturnReversalTest {

    @Mock private LedgerRepository ledgerRepository;
    @Mock private BrandEconomicsRepository brandEconomicsRepository;

    private LedgerService ledgerService;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(ledgerRepository.save(org.mockito.ArgumentMatchers.any(LedgerEntry.class))).thenAnswer(i -> i.getArgument(0));
        ledgerService = new LedgerService(ledgerRepository, brandEconomicsRepository, java.time.Clock.systemUTC());
        ReflectionTestUtils.setField(ledgerService, "globalCommissionRate", new BigDecimal("0.18"));
        ReflectionTestUtils.setField(ledgerService, "holdDays", 7);
    }

    private Order order() {
        Order o = mock(Order.class);
        lenient().when(o.getId()).thenReturn(1L);
        lenient().when(o.getCurrency()).thenReturn("EUR");
        return o;
    }

    private RefundQuote quote(String shipping) {
        return RefundQuote.of(List.of(
                new LineInput(10L, 1, new BigDecimal("100.00"), new BigDecimal("15.00"), new BigDecimal("2.85"),
                        new BigDecimal("82.15"), 0, 1),
                new LineInput(11L, 1, new BigDecimal("27.00"), new BigDecimal("4.05"), new BigDecimal("0.77"),
                        new BigDecimal("22.18"), 0, 1)), new BigDecimal(shipping));
    }

    private LedgerEntry shippingEntry(BigDecimal amount) {
        return LedgerEntry.builder()
                .id(99L).orderId(1L).brandPartnerId(7L)
                .totalAmount(amount).platformFee(BigDecimal.ZERO).brandPayout(amount)
                .commissionNet(BigDecimal.ZERO).commissionVat(BigDecimal.ZERO).commissionRate(BigDecimal.ZERO)
                .currency("EUR").entryType(LedgerEntryType.SHIPPING_REVENUE).status(LedgerEntryStatus.PENDING_RELEASE)
                .payoutEligibleAt(LocalDateTime.now()).build();
    }

    @Test
    void booksExactlyTheQuote_productAndShipping() {
        BrandEconomics eco = BrandEconomics.builder().pendingBalance(new BigDecimal("200.00")).build();
        when(brandEconomicsRepository.findByBrandPartner_Id(7L)).thenReturn(Optional.of(eco));
        when(ledgerRepository.findActivePaymentEntriesByOrderAndBrand(1L, 7L)).thenReturn(List.of());
        when(ledgerRepository.findActiveShippingEntriesByOrderAndBrand(1L, 7L))
                .thenReturn(List.of(shippingEntry(new BigDecimal("4.99"))));

        lenient().when(ledgerRepository.findHeldRevenueEligibleAt(anyLong(), anyLong()))
                .thenReturn(Optional.of(LocalDateTime.now().plusDays(7))); // order still in the payout hold

        ledgerService.recordReturnReversal(order(), 7L, quote("4.99"), "re_1");

        ArgumentCaptor<LedgerEntry> cap = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerRepository, times(3)).save(cap.capture());
        List<LedgerEntry> rows = cap.getAllValues();
        LedgerEntry shipping = rows.get(2);
        assertThat(rows.subList(0, 2)).extracting(LedgerEntry::getCommissionNet)
                .usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .containsExactly(new BigDecimal("-15.00"), new BigDecimal("-4.05"));
        assertThat(rows.get(0).getCommissionNet().add(rows.get(1).getCommissionNet())).isEqualByComparingTo("-19.05");
        assertThat(rows.get(0).getCommissionVat().add(rows.get(1).getCommissionVat())).isEqualByComparingTo("-3.62");
        assertThat(rows.get(0).getBrandPayout().add(rows.get(1).getBrandPayout())).isEqualByComparingTo("-104.33");
        assertThat(rows.get(0).getTotalAmount().add(rows.get(1).getTotalAmount())).isEqualByComparingTo("-127.00");
        assertThat(rows.get(0).getEntryType()).isEqualTo(LedgerEntryType.REFUND_REVERSAL);
        assertThat(rows.get(0).getExternalReferenceId()).isEqualTo("re_1");
        assertThat(shipping.getBrandPayout()).isEqualByComparingTo("-4.99");
        assertThat(shipping.getExternalReferenceId()).isEqualTo("re_1:SHIPPING");
        assertThat(eco.getPendingBalance()).isEqualByComparingTo("90.68"); // 200 - 104.33 - 4.99
    }

    @Test
    void noShippingEntry_whenQuoteShippingIsZero() {
        BrandEconomics eco = BrandEconomics.builder().pendingBalance(new BigDecimal("200.00")).build();
        when(brandEconomicsRepository.findByBrandPartner_Id(7L)).thenReturn(Optional.of(eco));
        when(ledgerRepository.findActivePaymentEntriesByOrderAndBrand(1L, 7L)).thenReturn(List.of());

        ledgerService.recordReturnReversal(order(), 7L, quote("0"), "re_1");

        verify(ledgerRepository, times(2)).save(any(LedgerEntry.class));
        verify(ledgerRepository, never()).findActiveShippingEntriesByOrderAndBrand(anyLong(), anyLong());
    }

    @Test
    void duplicateRefundId_savesNothing() {
        when(ledgerRepository.existsByExternalReferenceIdAndEntryType("re_1", LedgerEntryType.REFUND_REVERSAL))
                .thenReturn(true);

        ledgerService.recordReturnReversal(order(), 7L, quote("4.99"), "re_1");

        verify(ledgerRepository, never()).save(any(LedgerEntry.class));
    }

    @Test
    void notHeld_debitsPayoutThenDebt_neverPending() {
        BrandEconomics eco = BrandEconomics.builder().pendingBalance(new BigDecimal("50.00"))
                .payoutBalance(new BigDecimal("100.00")).outstandingDebt(BigDecimal.ZERO).build();
        when(brandEconomicsRepository.findByBrandPartner_Id(7L)).thenReturn(Optional.of(eco));
        when(ledgerRepository.findActivePaymentEntriesByOrderAndBrand(1L, 7L)).thenReturn(List.of());
        when(ledgerRepository.findHeldRevenueEligibleAt(1L, 7L)).thenReturn(Optional.empty());

        ledgerService.recordReturnReversal(order(), 7L, quote("0"), "re_1");

        assertThat(eco.getPendingBalance()).isEqualByComparingTo("50.00");
        assertThat(eco.getPayoutBalance()).isEqualByComparingTo("0");
        assertThat(eco.getOutstandingDebt()).isEqualByComparingTo("4.33");
        ArgumentCaptor<LedgerEntry> cap = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerRepository, times(2)).save(cap.capture());
        assertThat(cap.getAllValues()).extracting(LedgerEntry::getStatus)
                .containsOnly(LedgerEntryStatus.REVERSED);
    }

    @Test
    void held_reversalJoinsTheHold() {
        LocalDateTime t = LocalDateTime.now().plusDays(3);
        BrandEconomics eco = BrandEconomics.builder().pendingBalance(new BigDecimal("200.00")).build();
        when(brandEconomicsRepository.findByBrandPartner_Id(7L)).thenReturn(Optional.of(eco));
        when(ledgerRepository.findActivePaymentEntriesByOrderAndBrand(1L, 7L)).thenReturn(List.of());
        when(ledgerRepository.findHeldRevenueEligibleAt(1L, 7L)).thenReturn(Optional.of(t));

        ledgerService.recordReturnReversal(order(), 7L, quote("0"), "re_1");

        ArgumentCaptor<LedgerEntry> cap = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerRepository, times(2)).save(cap.capture());
        assertThat(cap.getAllValues()).extracting(LedgerEntry::getStatus)
                .containsOnly(LedgerEntryStatus.PENDING_RELEASE);
        assertThat(cap.getAllValues()).extracting(LedgerEntry::getPayoutEligibleAt).containsOnly(t);
        assertThat(eco.getPendingBalance()).isEqualByComparingTo("95.67");
    }

    private LedgerEntry original(long id, long orderItemId) {
        return LedgerEntry.builder().id(id).orderId(1L).brandPartnerId(7L).orderItemId(orderItemId)
                .commissionRate(new BigDecimal("0.15")).entryType(LedgerEntryType.ORDER_PAYMENT)
                .status(LedgerEntryStatus.PENDING_RELEASE).build();
    }

    @Test
    void oneReversalRowPerQuoteLine_eachLinkedToItsOwnOriginal() {
        BrandEconomics eco = BrandEconomics.builder().pendingBalance(new BigDecimal("200.00")).build();
        when(brandEconomicsRepository.findByBrandPartner_Id(7L)).thenReturn(Optional.of(eco));
        when(ledgerRepository.findActivePaymentEntriesByOrderAndBrand(1L, 7L))
                .thenReturn(List.of(original(201L, 10L), original(202L, 11L)));
        lenient().when(ledgerRepository.findHeldRevenueEligibleAt(anyLong(), anyLong()))
                .thenReturn(Optional.of(LocalDateTime.now().plusDays(7)));

        ledgerService.recordReturnReversal(order(), 7L, quote("0"), "re_1");

        ArgumentCaptor<LedgerEntry> cap = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerRepository, times(2)).save(cap.capture());
        LedgerEntry a = cap.getAllValues().get(0), b = cap.getAllValues().get(1);
        assertThat(a.getReversalOfEntryId()).isEqualTo(201L);
        assertThat(a.getOrderItemId()).isEqualTo(10L);
        assertThat(a.getCommissionNet()).isEqualByComparingTo("-15.00");
        assertThat(a.getCommissionVat()).isEqualByComparingTo("-2.85");
        assertThat(a.getBrandPayout()).isEqualByComparingTo("-82.15");
        assertThat(a.getTotalAmount()).isEqualByComparingTo("-100.00");
        assertThat(b.getReversalOfEntryId()).isEqualTo(202L);
        assertThat(b.getOrderItemId()).isEqualTo(11L);
        assertThat(b.getCommissionNet()).isEqualByComparingTo("-4.05");
        assertThat(b.getCommissionVat()).isEqualByComparingTo("-0.77");
        assertThat(b.getBrandPayout()).isEqualByComparingTo("-22.18");
        assertThat(b.getTotalAmount()).isEqualByComparingTo("-27.00");
        assertThat(a.getExternalReferenceId()).isEqualTo("re_1");
        assertThat(b.getExternalReferenceId()).isEqualTo("re_1");
        for (LedgerEntry e : cap.getAllValues()) { // V57: total = net + vat + payout
            assertThat(e.getTotalAmount()).isEqualByComparingTo(
                    e.getCommissionNet().add(e.getCommissionVat()).add(e.getBrandPayout()));
        }
    }
}
