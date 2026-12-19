package com.enunas.backend.ledger;

import com.enunas.backend.brandpartner.brandeconomics.BrandEconomics;
import com.enunas.backend.brandpartner.brandeconomics.BrandEconomicsRepository;
import com.enunas.backend.order.Order;
import com.enunas.backend.order.OrderItem;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Testcontainers
class LedgerBookingDateTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    @Test
    void paymentEntryAt2330UtcOn31JanIsBookedOn1Feb() {
        LedgerRepository ledgerRepository = mock(LedgerRepository.class);
        BrandEconomicsRepository brandEconomicsRepository = mock(BrandEconomicsRepository.class);
        Clock clock = Clock.fixed(Instant.parse("2027-01-31T23:30:00Z"), ZoneOffset.UTC);
        LedgerService service = new LedgerService(ledgerRepository, brandEconomicsRepository, clock);
        ReflectionTestUtils.setField(service, "globalCommissionRate", new BigDecimal("0.18"));
        ReflectionTestUtils.setField(service, "holdDays", 7);

        when(brandEconomicsRepository.findByBrandPartner_Id(5L)).thenReturn(Optional.of(BrandEconomics.builder().build()));
        OrderItem item = mock(OrderItem.class);
        when(item.getId()).thenReturn(10L);
        when(item.getBrandId()).thenReturn(5L);
        when(item.getLineTotal()).thenReturn(new BigDecimal("100.00"));
        when(item.getCommissionRate()).thenReturn(new BigDecimal("0.18"));
        Order order = mock(Order.class);
        when(order.getId()).thenReturn(1L);
        when(order.getCurrency()).thenReturn("EUR");
        when(order.getItems()).thenReturn(List.of(item));

        service.recordOrderPayment(order);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LedgerEntry>> cap = ArgumentCaptor.forClass(List.class);
        verify(ledgerRepository).saveAll(cap.capture());
        assertThat(cap.getValue().get(0).getBookingDate()).isEqualTo(LocalDate.of(2027, 2, 1));
    }

    @Test
    void migrationBackfillsBookingDateFromCreatedAtAsUtc() throws Exception {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion("57"))
                .load().migrate();

        try (Connection c = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement st = c.createStatement()) {
            st.execute("INSERT INTO users (id, email, password, role, enabled, admin_approved) VALUES " +
                    "(1, 'a@it.local', 'x', 'BRAND_PARTNER', true, true)");
            st.execute("INSERT INTO brand_partners (id, user_id, brand_name, slug, status, approved) VALUES " +
                    "(1, 1, 'Alpha', 'alpha', 'ACTIVE', true)");
            st.execute("INSERT INTO ledger_entries (brand_partner_id, total_amount, platform_fee, brand_payout, " +
                    "commission_rate, currency, entry_type, status, payout_eligible_at, moved_to_available, created_at) " +
                    "VALUES (1, 10, 0, 10, 0, 'EUR', 'SHIPPING_REVENUE', 'PENDING_RELEASE', now(), false, '2026-06-30 22:30:00')");
        }

        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .load().migrate();

        try (Connection c = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT booking_date FROM ledger_entries")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getObject(1, LocalDate.class)).isEqualTo(LocalDate.of(2026, 7, 1));
        }
    }
}
