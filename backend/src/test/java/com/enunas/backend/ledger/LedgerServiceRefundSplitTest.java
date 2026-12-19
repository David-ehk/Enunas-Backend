package com.enunas.backend.ledger;

import com.enunas.backend.brandpartner.brandeconomics.BrandEconomics;
import com.enunas.backend.brandpartner.brandeconomics.BrandEconomicsRepository;
import com.enunas.backend.order.Order;
import com.enunas.backend.order.OrderItem;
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
class LedgerServiceRefundSplitTest {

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

    private OrderItem productItem() {
        OrderItem it = mock(OrderItem.class);
        lenient().when(it.getId()).thenReturn(10L);
        lenient().when(it.getBrandId()).thenReturn(5L);
        lenient().when(it.getCommissionRate()).thenReturn(new BigDecimal("0.18"));
        lenient().when(it.getLineTotal()).thenReturn(new BigDecimal("100.00"));
        lenient().when(it.getLineGross()).thenReturn(new BigDecimal("100.00"));
        lenient().when(it.getCommissionNet()).thenReturn(new BigDecimal("18.00"));
        lenient().when(it.getCommissionVat()).thenReturn(BigDecimal.ZERO);
        lenient().when(it.getBrandPayoutAmount()).thenReturn(new BigDecimal("82.00"));
        return it;
    }

    private Order order(OrderItem item, String total) {
        Order o = mock(Order.class);
        lenient().when(o.getId()).thenReturn(1L);
        lenient().when(o.getCurrency()).thenReturn("EUR");
        lenient().when(o.getTotal()).thenReturn(new BigDecimal(total));
        lenient().when(o.getItems()).thenReturn(List.of(item));
        return o;
    }

    private LedgerEntry shippingEntry(BigDecimal amount) {
        return LedgerEntry.builder()
                .id(99L).orderId(1L).brandPartnerId(5L)
                .totalAmount(amount).platformFee(BigDecimal.ZERO).brandPayout(amount)
                .commissionNet(BigDecimal.ZERO).commissionVat(BigDecimal.ZERO).commissionRate(BigDecimal.ZERO)
                .currency("EUR").entryType(LedgerEntryType.SHIPPING_REVENUE).status(LedgerEntryStatus.PENDING_RELEASE)
                .payoutEligibleAt(LocalDateTime.now()).build();
    }

    @Test
    void orderWideCancel_reversesBothProductAndShippingEntries() {
        BrandEconomics eco = BrandEconomics.builder()
                .pendingBalance(new BigDecimal("86.99")) // 82.00 product + 4.99 shipping
                .build();
        when(brandEconomicsRepository.findByBrandPartner_Id(5L)).thenReturn(Optional.of(eco));

        Order ord = order(productItem(), "104.99"); // 100 product + 4.99 shipping

        when(ledgerRepository.existsByExternalReferenceIdAndEntryType("full-cancel", LedgerEntryType.REFUND_REVERSAL))
                .thenReturn(false);
        when(ledgerRepository.existsByExternalReferenceIdAndEntryType("full-cancel:SHIPPING", LedgerEntryType.REFUND_REVERSAL))
                .thenReturn(false);
        when(ledgerRepository.findActivePaymentEntriesByOrderAndBrand(1L, 5L)).thenReturn(List.of());
        when(ledgerRepository.findActiveShippingEntriesByOrderAndBrand(1L, 5L))
                .thenReturn(List.of(shippingEntry(new BigDecimal("4.99"))));

        lenient().when(ledgerRepository.findHeldRevenueEligibleAt(anyLong(), anyLong()))
                .thenReturn(Optional.of(LocalDateTime.now().plusDays(7))); // order still in the payout hold

        ledgerService.recordRefund(ord, new BigDecimal("104.99"), "full-cancel");

        // Both product (82.00) and shipping (4.99) fully reversed -> balance back to zero.
        assertThat(eco.getPendingBalance()).isEqualByComparingTo("0.00");

        ArgumentCaptor<LedgerEntry> cap = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerRepository, times(2)).save(cap.capture());
        List<LedgerEntry> saved = cap.getAllValues();
        assertThat(saved).extracting(LedgerEntry::getEntryType)
                .containsExactly(LedgerEntryType.REFUND_REVERSAL, LedgerEntryType.REFUND_REVERSAL);
        assertThat(saved.get(1).getExternalReferenceId()).isEqualTo("full-cancel:SHIPPING");
        assertThat(saved.get(1).getBrandPayout()).isEqualByComparingTo("-4.99");
    }

    private OrderItem item(long id, String net, String vat, String payout) {
        OrderItem it = mock(OrderItem.class);
        lenient().when(it.getId()).thenReturn(id);
        lenient().when(it.getBrandId()).thenReturn(5L);
        lenient().when(it.getCommissionRate()).thenReturn(new BigDecimal("0.10"));
        lenient().when(it.getLineTotal()).thenReturn(new BigDecimal("10.00"));
        lenient().when(it.getCommissionNet()).thenReturn(new BigDecimal(net));
        lenient().when(it.getCommissionVat()).thenReturn(new BigDecimal(vat));
        lenient().when(it.getBrandPayoutAmount()).thenReturn(new BigDecimal(payout));
        return it;
    }

    private LedgerEntry original(long id, long orderItemId) {
        return LedgerEntry.builder().id(id).orderId(1L).brandPartnerId(5L).orderItemId(orderItemId)
                .commissionRate(new BigDecimal("0.10")).entryType(LedgerEntryType.ORDER_PAYMENT)
                .status(LedgerEntryStatus.PENDING_RELEASE).build();
    }

    private void assertV57(List<LedgerEntry> rows) {
        for (LedgerEntry e : rows) {
            assertThat(e.getTotalAmount()).isEqualByComparingTo(
                    e.getCommissionNet().add(e.getCommissionVat()).add(e.getBrandPayout()));
        }
    }

    @Test
    void thirdRefund_overThreeItems_oneRowPerItem_runningSumRounding() {
        BrandEconomics eco = BrandEconomics.builder().pendingBalance(new BigDecimal("500.00")).build();
        when(brandEconomicsRepository.findByBrandPartner_Id(5L)).thenReturn(Optional.of(eco));
        Order ord = mock(Order.class);
        lenient().when(ord.getId()).thenReturn(1L);
        lenient().when(ord.getCurrency()).thenReturn("EUR");
        lenient().when(ord.getTotal()).thenReturn(new BigDecimal("30.00"));
        List<OrderItem> threeItems = List.of(
                item(10L, "1.00", "0.19", "8.81"), item(11L, "1.00", "0.19", "8.81"), item(12L, "1.00", "0.19", "8.81"));
        lenient().when(ord.getItems()).thenReturn(threeItems);
        when(ledgerRepository.findActivePaymentEntriesByOrderAndBrand(1L, 5L))
                .thenReturn(List.of(original(101L, 10L), original(102L, 11L), original(103L, 12L)));
        lenient().when(ledgerRepository.findHeldRevenueEligibleAt(anyLong(), anyLong()))
                .thenReturn(Optional.of(LocalDateTime.now().plusDays(7)));

        ledgerService.recordRefund(ord, new BigDecimal("10.00"), "third");

        ArgumentCaptor<LedgerEntry> cap = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerRepository, times(3)).save(cap.capture());
        List<LedgerEntry> rows = cap.getAllValues();
        assertThat(rows).extracting(LedgerEntry::getReversalOfEntryId).containsExactly(101L, 102L, 103L);
        assertThat(rows).extracting(LedgerEntry::getOrderItemId).containsExactly(10L, 11L, 12L);
        assertThat(rows).extracting(LedgerEntry::getCommissionNet)
                .usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .containsExactly(new BigDecimal("-0.33"), new BigDecimal("-0.34"), new BigDecimal("-0.33"));
        assertThat(rows).extracting(LedgerEntry::getCommissionVat)
                .usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .containsExactly(new BigDecimal("-0.06"), new BigDecimal("-0.07"), new BigDecimal("-0.06"));
        assertThat(rows).extracting(LedgerEntry::getBrandPayout)
                .usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .containsExactly(new BigDecimal("-2.94"), new BigDecimal("-2.93"), new BigDecimal("-2.94"));
        // sums equal the old single-row total: round(3.00/3)=1.00, round(0.57/3)=0.19, round(26.43/3)=8.81
        assertThat(rows.stream().map(LedgerEntry::getTotalAmount).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("-10.00");
        assertThat(eco.getPendingBalance()).isEqualByComparingTo("491.19");
        assertV57(rows);
    }

    @Test
    void halfRefund_overFourCentItems_noRowFlipsSign_andRowsSumToRoundedTotal() {
        BrandEconomics eco = BrandEconomics.builder().pendingBalance(new BigDecimal("500.00")).build();
        when(brandEconomicsRepository.findByBrandPartner_Id(5L)).thenReturn(Optional.of(eco));
        Order ord = mock(Order.class);
        lenient().when(ord.getId()).thenReturn(1L);
        lenient().when(ord.getCurrency()).thenReturn("EUR");
        lenient().when(ord.getTotal()).thenReturn(new BigDecimal("4.04"));
        List<OrderItem> fourItems = List.of(
                item(10L, "0.01", "0.00", "1.00"), item(11L, "0.01", "0.00", "1.00"),
                item(12L, "0.01", "0.00", "1.00"), item(13L, "0.01", "0.00", "1.00"));
        lenient().when(ord.getItems()).thenReturn(fourItems);
        when(ledgerRepository.findActivePaymentEntriesByOrderAndBrand(1L, 5L)).thenReturn(List.of());
        lenient().when(ledgerRepository.findHeldRevenueEligibleAt(anyLong(), anyLong()))
                .thenReturn(Optional.of(LocalDateTime.now().plusDays(7)));

        ledgerService.recordRefund(ord, new BigDecimal("2.02"), "half");

        ArgumentCaptor<LedgerEntry> cap = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerRepository, times(4)).save(cap.capture());
        List<LedgerEntry> rows = cap.getAllValues();
        assertThat(rows).allSatisfy(r -> {
            assertThat(r.getPlatformFee().signum()).isLessThanOrEqualTo(0);
            assertThat(r.getBrandPayout().signum()).isLessThanOrEqualTo(0);
        });
        assertThat(rows.stream().map(LedgerEntry::getPlatformFee).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("-0.02");
    }

    @Test
    void shippingReversal_oneRowPerShippingOriginal() {
        BrandEconomics eco = BrandEconomics.builder().pendingBalance(new BigDecimal("50.00")).build();
        when(brandEconomicsRepository.findByBrandPartner_Id(5L)).thenReturn(Optional.of(eco));
        when(ledgerRepository.findActiveShippingEntriesByOrderAndBrand(1L, 5L)).thenReturn(List.of(
                shippingEntry(new BigDecimal("2.50")),
                LedgerEntry.builder().id(98L).orderId(1L).brandPartnerId(5L).totalAmount(new BigDecimal("2.49"))
                        .platformFee(BigDecimal.ZERO).brandPayout(new BigDecimal("2.49"))
                        .entryType(LedgerEntryType.SHIPPING_REVENUE).status(LedgerEntryStatus.PENDING_RELEASE).build()));
        lenient().when(ledgerRepository.findHeldRevenueEligibleAt(anyLong(), anyLong()))
                .thenReturn(Optional.of(LocalDateTime.now().plusDays(7)));

        ledgerService.reverseShippingForEmptiedBrand(order(productItem(), "104.99"), 5L, "empty");

        ArgumentCaptor<LedgerEntry> cap = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerRepository, times(2)).save(cap.capture());
        List<LedgerEntry> rows = cap.getAllValues();
        assertThat(rows).extracting(LedgerEntry::getReversalOfEntryId).containsExactly(99L, 98L);
        assertThat(rows).extracting(LedgerEntry::getBrandPayout)
                .usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .containsExactly(new BigDecimal("-2.50"), new BigDecimal("-2.49"));
        assertThat(rows).extracting(LedgerEntry::getExternalReferenceId).containsOnly("empty:SHIPPING");
        assertThat(eco.getPendingBalance()).isEqualByComparingTo("45.01");
        assertV57(rows);
    }

    @Test
    void itemCancellation_oneRowPerItem_ownAmountsAndOriginal() {
        BrandEconomics eco = BrandEconomics.builder().pendingBalance(new BigDecimal("500.00")).build();
        when(brandEconomicsRepository.findByBrandPartner_Id(5L)).thenReturn(Optional.of(eco));
        when(ledgerRepository.findActivePaymentEntriesByOrderAndBrand(1L, 5L))
                .thenReturn(List.of(original(101L, 10L), original(102L, 11L)));
        lenient().when(ledgerRepository.findHeldRevenueEligibleAt(anyLong(), anyLong()))
                .thenReturn(Optional.of(LocalDateTime.now().plusDays(7)));

        List<OrderItem> cancelled = List.of(item(10L, "1.00", "0.19", "8.81"), item(11L, "2.00", "0.38", "7.62"));
        ledgerService.recordItemCancellationReversal(order(productItem(), "30.00"), cancelled, "cx");

        ArgumentCaptor<LedgerEntry> cap = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerRepository, times(2)).save(cap.capture());
        List<LedgerEntry> rows = cap.getAllValues();
        assertThat(rows).extracting(LedgerEntry::getReversalOfEntryId).containsExactly(101L, 102L);
        assertThat(rows).extracting(LedgerEntry::getBrandPayout)
                .usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .containsExactly(new BigDecimal("-8.81"), new BigDecimal("-7.62"));
        assertThat(rows).extracting(LedgerEntry::getTotalAmount)
                .usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .containsExactly(new BigDecimal("-10.00"), new BigDecimal("-10.00"));
        assertV57(rows);
    }

    @Test
    void sameRefundIdTwice_addsNoRows_onEveryPath() {
        when(ledgerRepository.existsByExternalReferenceIdAndEntryType("dup", LedgerEntryType.REFUND_REVERSAL)).thenReturn(true);
        when(ledgerRepository.existsByExternalReferenceIdAndEntryType("dup:SHIPPING", LedgerEntryType.REFUND_REVERSAL)).thenReturn(true);
        Order ord = order(productItem(), "104.99");

        ledgerService.recordRefund(ord, new BigDecimal("104.99"), "dup");
        ledgerService.recordItemCancellationReversal(ord, List.of(productItem()), "dup");
        ledgerService.reverseShippingForEmptiedBrand(ord, 5L, "dup");

        verify(ledgerRepository, never()).save(any(LedgerEntry.class));
    }
}
