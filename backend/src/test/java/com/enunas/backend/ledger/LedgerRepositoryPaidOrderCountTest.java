package com.enunas.backend.ledger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@ActiveProfiles("test")
class LedgerRepositoryPaidOrderCountTest {

    @Autowired private LedgerRepository ledgerRepository;

    private LedgerEntry entry(long orderId, LedgerEntryType type) {
        return LedgerEntry.builder().orderId(orderId).brandPartnerId(1L)
                .totalAmount(BigDecimal.TEN).platformFee(BigDecimal.ONE).brandPayout(BigDecimal.TEN)
                .commissionRate(new BigDecimal("0.1800")).currency("EUR").entryType(type)
                .status(LedgerEntryStatus.PENDING_RELEASE).payoutEligibleAt(LocalDateTime.now()).bookingDate(LocalDate.of(2026, 12, 18)).build();
    }

    @Test
    void countsDistinctPaidOrdersNotItemsRefundsOrShipping() {
        // Order 10 has two items (two ORDER_PAYMENT rows) => one sale.
        ledgerRepository.save(entry(10, LedgerEntryType.ORDER_PAYMENT));
        ledgerRepository.save(entry(10, LedgerEntryType.ORDER_PAYMENT));
        ledgerRepository.save(entry(10, LedgerEntryType.SHIPPING_REVENUE));
        ledgerRepository.save(entry(11, LedgerEntryType.ORDER_PAYMENT));
        ledgerRepository.save(entry(11, LedgerEntryType.REFUND_REVERSAL));

        LocalDateTime start = LocalDate.now().withDayOfMonth(1).atStartOfDay();
        List<LedgerRepository.AccountingPeriodAggregate> rows =
                ledgerRepository.aggregateAccountingByBrandForPeriod(start, start.plusMonths(1));

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getPaidOrderCount()).isEqualTo(2L);
    }
}
