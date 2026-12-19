package com.enunas.backend.ledger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@ActiveProfiles("test")
class LedgerAppendOnlyTest {

    @Autowired private LedgerRepository ledgerRepository;
    @Autowired private JdbcTemplate jdbc;

    private long savedEntry() {
        return ledgerRepository.saveAndFlush(LedgerEntry.builder().orderId(1L).brandPartnerId(1L)
                .totalAmount(BigDecimal.TEN).platformFee(BigDecimal.ONE).brandPayout(BigDecimal.TEN)
                .commissionRate(new BigDecimal("0.1800")).currency("EUR").entryType(LedgerEntryType.ORDER_PAYMENT)
                .status(LedgerEntryStatus.PENDING_RELEASE).payoutEligibleAt(LocalDateTime.now().minusDays(1))
                .bookingDate(LocalDate.of(2026, 12, 18)).build()).getId();
    }

    @Test
    void deletingALedgerRowIsRefused() {
        long id = savedEntry();
        assertThatThrownBy(() -> jdbc.update("DELETE FROM ledger_entries WHERE id = ?", id))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
    }

    @Test
    void changingTotalAmountIsRefused() {
        long id = savedEntry();
        assertThatThrownBy(() -> jdbc.update("UPDATE ledger_entries SET total_amount = 99 WHERE id = ?", id))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
    }

    @Test
    void changingBookingDateIsRefused() {
        long id = savedEntry();
        assertThatThrownBy(() -> jdbc.update("UPDATE ledger_entries SET booking_date = '2020-01-01' WHERE id = ?", id))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
    }

    @Test
    void newColumnsAreFrozenByDefault() {
        long id = savedEntry();
        jdbc.execute("ALTER TABLE ledger_entries ADD COLUMN tmp_probe int");
        // the failed UPDATE aborts the test transaction; the rollback also undoes the ALTER TABLE
        assertThatThrownBy(() -> jdbc.update("UPDATE ledger_entries SET tmp_probe = 1 WHERE id = ?", id))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
    }

    @Test
    void changingStatusAndMovedToAvailableIsAllowed() {
        long id = savedEntry();
        int n = jdbc.update("UPDATE ledger_entries SET status = 'AVAILABLE', moved_to_available = true WHERE id = ?", id);
        assertThat(n).isEqualTo(1);
    }

    @Test
    void releasePendingBalancesStillWorks() {
        long id = savedEntry();
        List<LedgerEntry> due = ledgerRepository.findReleasableEntries(LocalDateTime.now());
        assertThat(due).extracting(LedgerEntry::getId).contains(id);

        ledgerRepository.markAsAvailable(List.of(id));

        LedgerEntry after = ledgerRepository.findById(id).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(LedgerEntryStatus.AVAILABLE);
        assertThat(after.isMovedToAvailable()).isTrue();
    }
}
