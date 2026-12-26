package com.enunas.backend.payout;

import com.enunas.backend.brandpartner.brandpayoutprofile.BrandPayoutProfile;
import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfile;
import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfileRepository;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.payout.dto.MarkAsPaidDto;
import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/** At most one open payout per brand and type (audit P2). Every brand here has sold 50.00: 41.00 + 4.90 for it. */
class PayoutGenerationIntegrationTest extends AbstractDiscountIntegrationTest {

    @Autowired PayoutGenerationScheduler monthlyJob;
    @Autowired PayoutService payoutService;
    @MockitoSpyBean PayoutRepository payoutRepository;
    @MockitoBean EmailService emailService;
    @Autowired TransactionTemplate tx;
    @Autowired BrandShippingProfileRepository brandShippingProfileRepository;

    @Test
    void parallelGeneration_createsEveryPayoutOnce() throws Exception {
        List<Long> brands = brandsWithBalance("brand-a", "brand-b");
        String admin = login("admin@it.local", "Admin123!");
        for (int round = 0; round < 20; round++) {
            jdbc.update("DELETE FROM payouts");
            CyclicBarrier start = new CyclicBarrier(2);
            Supplier<ResponseEntity<String>> call = () -> {
                await(start);
                return generate(admin);
            };
            var first = CompletableFuture.supplyAsync(call);
            var second = CompletableFuture.supplyAsync(call);
            assertThat(List.of(first.get(30, TimeUnit.SECONDS).getStatusCode().value(),
                    second.get(30, TimeUnit.SECONDS).getStatusCode().value()))
                    .as("round %s", round).contains(200).isSubsetOf(200, 409);
            for (long brand : brands) {
                assertThat(openPayouts(brand)).as("round %s", round).containsExactly("REVENUE 41.00", "SHIPPING 4.90");
            }
        }
    }

    @Test
    void theSlowerCall_getsAReadable409() throws Exception {
        long brand = brandsWithBalance("brand-a").get(0);
        String admin = login("admin@it.local", "Admin123!");

        ResponseEntity<String> slower = whileAnotherCallCreatesThePayoutsOf(brand, () -> generate(admin));

        assertThat(slower.getStatusCode().value()).isEqualTo(409);
        assertThat(slower.getBody()).contains("Auszahlungen").contains("neu laden");
        assertThat(openPayouts(brand)).containsExactly("REVENUE 41.00", "SHIPPING 4.90");
    }

    @Test
    void monthlyJob_goesOnWhenOneBrandCollides() throws Exception {
        List<Long> brands = brandsWithBalance("brand-a", "brand-b", "brand-c");

        whileAnotherCallCreatesThePayoutsOf(brands.get(1), () -> {
            monthlyJob.runPayoutGeneration();
            return null;
        });

        for (long brand : brands) {
            assertThat(openPayouts(brand)).containsExactly("REVENUE 41.00", "SHIPPING 4.90");
        }
    }

    @Test
    void twoPaidCallsAtTheSameMoment_bookTheAmountOnce() throws Exception {
        long brand = brandsWithBalance("brand-a").get(0);
        String admin = login("admin@it.local", "Admin123!");
        long revenue = approvedRevenuePayout(brand, admin);

        ResponseEntity<String> second = whileNotCommitted(
                () -> payoutService.markAsPaid(revenue, reference("BANK-1"), "admin@it.local"),
                () -> pay(admin, revenue, "BANK-2"));

        assertThat(jdbc.queryForList("SELECT external_reference_id FROM ledger_entries "
                + "WHERE entry_type = 'PAYOUT_TRANSFER'", String.class)).containsExactly("BANK-1");
        assertThat(second.getStatusCode().value()).isEqualTo(409);
        // 45.90 minus 41.00
        assertThat(jdbc.queryForMap("SELECT payout_balance, outstanding_debt FROM brand_economics WHERE brand_id = ?", brand))
                .hasToString("{payout_balance=4.90, outstanding_debt=0.00}");
    }

    @Test
    void cancelWhileThePayoutIsBeingPaid_isRefused() throws Exception {
        long brand = brandsWithBalance("brand-a").get(0);
        String admin = login("admin@it.local", "Admin123!");
        long revenue = approvedRevenuePayout(brand, admin);

        ResponseEntity<String> cancel = whileNotCommitted(
                () -> payoutService.markAsPaid(revenue, reference("BANK-1"), "admin@it.local"),
                () -> payoutAction(admin, revenue, "cancel"));

        assertThat(cancel.getStatusCode().value()).isEqualTo(409);
        assertThat(statusOf(revenue)).isEqualTo("PAID");
    }

    @Test
    void approveWhileThePayoutIsBeingCancelled_isRefused() throws Exception {
        long brand = brandsWithBalance("brand-a").get(0);
        String admin = login("admin@it.local", "Admin123!");
        generate(admin);
        long revenue = revenuePayout(brand);

        ResponseEntity<String> approve = whileNotCommitted(
                () -> payoutService.cancelPayout(revenue),
                () -> payoutAction(admin, revenue, "approve"));

        assertThat(approve.getStatusCode().value()).isEqualTo(409);
        assertThat(statusOf(revenue)).isEqualTo("CANCELLED");
    }

    @Test
    void payoutPaidWhileTheNextRunChecksTheBrand_isNotCreatedAgain() throws Exception {
        long brand = brandsWithBalance("brand-a").get(0);
        String admin = login("admin@it.local", "Admin123!");
        long revenue = approvedRevenuePayout(brand, admin);
        jdbc.update("UPDATE payouts SET status = 'CANCELLED' WHERE type = 'SHIPPING'");
        doAnswer(check -> {
            assertThat(pay(admin, revenue, "BANK-1").getStatusCode().value()).isEqualTo(200);
            return !openPayouts(brand).isEmpty();
        }).when(payoutRepository).existsByBrandPartnerIdAndStatusIn(eq(brand), any());

        assertThat(generate(admin).getStatusCode().value()).isEqualTo(200);

        // 45.90 minus the 41.00 just paid
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM payouts WHERE status = 'PENDING'",
                BigDecimal.class)).isEqualByComparingTo("4.90");
    }

    @Test
    void monthlyJob_goesOnAfterAnErrorAndMailsTheAdminWhatHappened() {
        List<Long> brands = brandsWithBalance("brand-failing", "brand-open", "brand-no-profile", "brand-good");
        generate(login("admin@it.local", "Admin123!"));
        jdbc.update("DELETE FROM payouts WHERE brand_partner_id <> ?", brands.get(1));
        jdbc.update("DELETE FROM brand_payout_profiles WHERE brand_id = ?", brands.get(2));

        whilePayoutsFailFor(brands.get(0), monthlyJob::runPayoutGeneration);

        assertThat(openPayouts(brands.get(0))).isEmpty();
        assertThat(openPayouts(brands.get(3))).containsExactly("REVENUE 41.00", "SHIPPING 4.90");
        String mail = adminMail();
        assertThat(mail).contains("Erstellte Auszahlungen: 2").doesNotContain("brand-good", "DE89", "IBAN");
        assertThat(mail.lines().filter(line -> line.startsWith("- "))).satisfiesExactlyInAnyOrder(
                line -> assertThat(line).contains("brand-open").contains("offene Auszahlung"),
                line -> assertThat(line).contains("brand-no-profile").contains("kein Auszahlungsprofil"),
                line -> assertThat(line).contains("brand-failing"));
        assertThat(mail.indexOf("brand-failing")).isGreaterThan(mail.indexOf("Fehler"));
    }

    @Test
    void monthlyJob_mailsAlsoWhenNothingWasCreated() {
        monthlyJob.runPayoutGeneration();

        assertThat(adminMail()).contains("Erstellte Auszahlungen: 0");
    }

    @Test
    void monthlyJob_survivesAMailError() {
        long brand = brandsWithBalance("brand-a").get(0);
        doThrow(new RuntimeException("mail server down")).when(emailService)
                .sendPlainTextEmail(anyString(), anyString(), anyString());

        monthlyJob.runPayoutGeneration();

        adminMail();
        assertThat(openPayouts(brand)).containsExactly("REVENUE 41.00", "SHIPPING 4.90");
    }

    @Test
    void theButton_createsTheOthersAndStillReportsTheError() {
        List<Long> brands = brandsWithBalance("brand-failing", "brand-good");
        String admin = login("admin@it.local", "Admin123!");

        whilePayoutsFailFor(brands.get(0), () -> {
            ResponseEntity<String> response = generate(admin);
            assertThat(response.getStatusCode().value()).isEqualTo(409);
            assertThat(response.getBody()).contains("brand-failing").doesNotContain("DE89");
        });

        assertThat(openPayouts(brands.get(1))).containsExactly("REVENUE 41.00", "SHIPPING 4.90");
    }

    // ===== Steps =====

    private List<Long> brandsWithBalance(String... slugs) {
        seedCustomer();
        seedAdmin();
        String customer = login("customer@it.local", "Customer123!");
        List<Long> ids = new ArrayList<>();
        for (String slug : slugs) {
            BrandFixture b = seedBrand(slug, slug, "0.18");
            brandPayoutProfileRepository.save(BrandPayoutProfile.builder().brandPartner(b.brand())
                    .iban("DE89370400440532013000").bankAccountHolder(slug).build());
            brandShippingProfileRepository.save(BrandShippingProfile.builder().brandPartner(b.brand())
                    .shippingCost(new BigDecimal("4.90")).build());
            long order = orderId(postOrder(customer, null,
                    List.of(item(seedListing(b.brand(), b.user(), "50.00", 5), 1))));
            confirmPaid(order);
            releaseAllPending(order);
            ids.add(b.brand().getId());
        }
        return ids;
    }

    /** The payouts of {@code brand} are written but not committed when {@code call} starts; the commit follows once it waits or has ended. */
    private <T> T whileAnotherCallCreatesThePayoutsOf(long brand, Supplier<T> call) throws Exception {
        CompletableFuture<T> running = tx.execute(status -> {
            for (String values : List.of("'REVENUE', 41.00", "'SHIPPING', 4.90")) {
                jdbc.update("INSERT INTO payouts (brand_partner_id, type, amount, debt_absorbed, status, iban, "
                        + "bank_account_holder, currency, created_at) VALUES (?, " + values
                        + ", 0, 'PENDING', 'DE89370400440532013000', 'x', 'EUR', now())", brand);
            }
            var started = CompletableFuture.supplyAsync(call);
            awaitRowWaitOrEnd("payouts", started);
            return started;
        });
        return running.get(30, TimeUnit.SECONDS);
    }

    /**
     * {@code first} is done but not committed when {@code second} starts; the commit follows once second waits or
     * has ended. The ledger is locked meanwhile, so a second booking that did not wait for the payout stops
     * between reading the status and reading the balance: the timing in which the amount was booked twice.
     */
    private <T> T whileNotCommitted(Runnable first, Supplier<T> second) throws Exception {
        CompletableFuture<T> running = tx.execute(status -> {
            jdbc.execute("LOCK TABLE ledger_entries IN SHARE ROW EXCLUSIVE MODE");
            first.run();
            var started = CompletableFuture.supplyAsync(second);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (!started.isDone() && jdbc.queryForObject(
                    "SELECT count(*) FROM pg_locks WHERE NOT granted", Long.class) == 0) {
                assertThat(System.nanoTime()).as("the request neither waited nor ended").isLessThan(deadline);
                Thread.onSpinWait();
            }
            return started;
        });
        return running.get(30, TimeUnit.SECONDS);
    }

    private long approvedRevenuePayout(long brand, String admin) {
        generate(admin);
        long id = revenuePayout(brand);
        assertThat(payoutAction(admin, id, "approve").getStatusCode().value()).isEqualTo(200);
        return id;
    }

    private long revenuePayout(long brand) {
        return jdbc.queryForObject("SELECT id FROM payouts WHERE brand_partner_id = ? AND type = 'REVENUE'", Long.class, brand);
    }

    private String statusOf(long payout) {
        return jdbc.queryForObject("SELECT status FROM payouts WHERE id = ?", String.class, payout);
    }

    private static MarkAsPaidDto reference(String reference) {
        MarkAsPaidDto dto = new MarkAsPaidDto();
        ReflectionTestUtils.setField(dto, "externalReference", reference);
        return dto;
    }

    private ResponseEntity<String> pay(String adminToken, long payout, String reference) {
        return rest.exchange("/admin/payouts/" + payout + "/paid", HttpMethod.POST,
                new HttpEntity<>(Map.of("externalReference", reference), auth(adminToken)), String.class);
    }

    private ResponseEntity<String> payoutAction(String adminToken, long payout, String action) {
        return rest.exchange("/admin/payouts/" + payout + "/" + action, HttpMethod.POST,
                new HttpEntity<>(auth(adminToken)), String.class);
    }

    /** The database refuses every payout of {@code brand}; its error text holds the whole row with the IBAN. */
    private void whilePayoutsFailFor(long brand, Runnable run) {
        jdbc.execute("ALTER TABLE payouts ADD CONSTRAINT test_refused CHECK (brand_partner_id <> " + brand + ")");
        try {
            run.run();
        } finally {
            jdbc.execute("ALTER TABLE payouts DROP CONSTRAINT test_refused");
        }
    }

    private String adminMail() {
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendPlainTextEmail(eq("seed-admin@test.local"), anyString(), text.capture());
        return text.getValue();
    }

    private ResponseEntity<String> generate(String adminToken) {
        return rest.exchange("/admin/payouts/generate", HttpMethod.POST, new HttpEntity<>(auth(adminToken)), String.class);
    }

    private List<String> openPayouts(long brand) {
        return jdbc.queryForList("SELECT type || ' ' || amount FROM payouts WHERE brand_partner_id = ? "
                + "AND status IN ('PENDING', 'APPROVED') ORDER BY type, id", String.class, brand);
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(20, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
