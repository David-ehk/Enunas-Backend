package com.enunas.backend.tax;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.user.Role;
import com.enunas.backend.user.User;
import com.enunas.backend.brandpartner.BrandPartner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class VatIdVerificationIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final FakeEvatr EVATR = new FakeEvatr();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("app.tax.evatr-base-url", EVATR::baseUrl);
        r.add("app.tax.own-vat-id", () -> "DE123456789");
    }

    @BeforeEach
    void reset() { EVATR.reset(); }

    private long seedBrandWithVatId(boolean pending) {
        User u = seedUser("vat-brand@it.local", "Brand123!", Role.BRAND_PARTNER);
        BrandPartner b = brandPartnerRepository.save(BrandPartner.builder().user(u)
                .brandName("Vat Brand").slug("vat-brand").vatId("FR12345678901")
                .legalName("Acme SARL").addressCity("Paris").build());
        return b.getId();
    }

    @SuppressWarnings("rawtypes")
    private ResponseEntity<Map> post(String path, String token) {
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(auth(token)), Map.class);
    }

    @Test
    void adminVerify_storesTimestampAndRawAnswer_andExposesIt() {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        var resp = post("/admin/brands/" + id + "/verify-vat-id", login("admin@it.local", "Admin123!"));
        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody().get("vatIdVerifiedAt")).isNotNull();
        assertThat((String) resp.getBody().get("vatIdVerificationResult")).contains("evatr-0000");
        assertThat(brandPartnerRepository.findById(id).orElseThrow().getVatIdVerificationResult())
                .isEqualTo(FakeEvatr.VALID);
    }

    @Test
    void adminVerify_upstream503_is502_andStoresNothing() {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        EVATR.status = 503;
        var resp = post("/admin/brands/" + id + "/verify-vat-id", login("admin@it.local", "Admin123!"));
        assertThat(resp.getStatusCode().value()).isEqualTo(502);
        assertThat(brandPartnerRepository.findById(id).orElseThrow().getVatIdVerifiedAt()).isNull();
    }

    @Test
    void approve_verifiesVatId() {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        post("/admin/brands/" + id + "/approve", login("admin@it.local", "Admin123!"));
        assertThat(brandPartnerRepository.findById(id).orElseThrow().getVatIdVerifiedAt()).isNotNull();
    }

    @Test
    void approve_withUpstreamDown_stillApproves() {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        EVATR.status = 503;
        var resp = post("/admin/brands/" + id + "/approve", login("admin@it.local", "Admin123!"));
        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        BrandPartner b = brandPartnerRepository.findById(id).orElseThrow();
        assertThat(b.isApproved()).isTrue();
        assertThat(b.getVatIdVerifiedAt()).isNull();
    }

    @Test
    void brandPatch_changingVatId_triggersVerification_unchangedDoesNot() {
        long id = seedBrandWithVatId(true);
        String token = login("vat-brand@it.local", "Brand123!");
        rest.exchange("/brandpartner/me", HttpMethod.PATCH,
                new HttpEntity<>(Map.of("vatId", "FR12345678901"), auth(token)), Map.class);
        assertThat(EVATR.calls.get()).isZero();
        var resp = rest.exchange("/brandpartner/me", HttpMethod.PATCH,
                new HttpEntity<>(Map.of("vatId", "FR99999999999"), auth(token)), Map.class);
        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(EVATR.calls.get()).isEqualTo(1);
        assertThat(brandPartnerRepository.findById(id).orElseThrow().getVatIdVerifiedAt()).isNotNull();
    }
}
