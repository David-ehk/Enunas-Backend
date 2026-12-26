package com.enunas.backend.payout;

import com.enunas.backend.brandpartner.brandpayoutprofile.BrandPayoutProfile;
import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfile;
import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfileRepository;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/** At most one open payout per brand and type (audit P2). Every brand here has sold 50.00: 41.00 + 4.90 for it. */
class PayoutGenerationIntegrationTest extends AbstractDiscountIntegrationTest {

    @Autowired PayoutGenerationScheduler weeklyJob;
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
    void weeklyJob_goesOnWhenOneBrandCollides() throws Exception {
        List<Long> brands = brandsWithBalance("brand-a", "brand-b", "brand-c");

        whileAnotherCallCreatesThePayoutsOf(brands.get(1), () -> {
            weeklyJob.runWeeklyPayoutGeneration();
            return null;
        });

        for (long brand : brands) {
            assertThat(openPayouts(brand)).containsExactly("REVENUE 41.00", "SHIPPING 4.90");
        }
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
