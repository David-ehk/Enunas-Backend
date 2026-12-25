package com.enunas.backend.admin.integration;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.BrandStatus;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

/** "Ablehnen" answers an application. It is no way to lift a suspension or to end a running brand. */
@SuppressWarnings("rawtypes")
class AdminBrandRejectionIntegrationTest extends AbstractDiscountIntegrationTest {

    @MockitoBean private EmailService emailService;

    private String admin;
    private BrandPartner brand;

    @BeforeEach
    void seed() {
        seedAdmin();
        admin = login("admin@it.local", "Admin123!");
        brand = seedBrand("Acme", "acme", "0.15").brand();
    }

    @Test
    void waitingBrand_canBeRejected() {
        setStatus(BrandStatus.PENDING_REVIEW);

        ResponseEntity<Map> resp = reject();

        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(200);
        assertThat(resp.getBody().get("status")).isEqualTo("REJECTED");
        assertThat(brandPartnerRepository.findById(brand.getId()).orElseThrow().getStatus())
                .isEqualTo(BrandStatus.REJECTED);
    }

    @ParameterizedTest
    @EnumSource(value = BrandStatus.class, mode = EnumSource.Mode.EXCLUDE, names = "PENDING_REVIEW")
    void brandInAnyOtherStatus_cannotBeRejected(BrandStatus status) {
        setStatus(status);
        List<String> before = brandAndUser();

        ResponseEntity<Map> resp = reject();

        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(409);
        assertThat(resp.getBody().get("message"))
                .isEqualTo("Nur eine Marke, die auf Freigabe wartet, kann abgelehnt werden.");
        assertThat(brandAndUser()).isEqualTo(before);
        verifyNoInteractions(emailService);
    }

    private void setStatus(BrandStatus status) {
        jdbc.update("UPDATE brand_partners SET status = ? WHERE id = ?", status.name(), brand.getId());
    }

    private ResponseEntity<Map> reject() {
        return rest.exchange("/admin/brands/" + brand.getId() + "/reject", HttpMethod.POST,
                new HttpEntity<>(auth(admin)), Map.class);
    }

    private List<String> brandAndUser() {
        return jdbc.queryForList("SELECT b::text || u::text FROM brand_partners b JOIN users u ON u.id = b.user_id",
                String.class);
    }
}
