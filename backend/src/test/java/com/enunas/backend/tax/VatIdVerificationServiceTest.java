package com.enunas.backend.tax;

import com.enunas.backend.brandpartner.BrandPartner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VatIdVerificationServiceTest {

    private final FakeEvatr evatr = new FakeEvatr();
    private final VatIdVerificationService service =
            new VatIdVerificationService(evatr.baseUrl(), "DE123456789");

    private BrandPartner brand() {
        return BrandPartner.builder().vatId("FR12345678901").legalName("Acme SARL")
                .addressStreet("1 Rue X").addressPostalCode("75001").addressCity("Paris").build();
    }

    @BeforeEach
    void reset() { evatr.reset(); }

    @Test
    void sendsQualifiedRequestAndStoresRawAnswer() {
        BrandPartner b = brand();
        service.verify(b);
        assertThat(evatr.lastRequest).contains("\"anfragendeUstid\":\"DE123456789\"",
                "\"angefragteUstid\":\"FR12345678901\"", "\"firmenname\":\"Acme SARL\"",
                "\"ort\":\"Paris\"", "\"plz\":\"75001\"", "\"strasse\":\"1 Rue X\"", "[POST]");
        assertThat(b.getVatIdVerifiedAt()).isNotNull();
        assertThat(b.getVatIdVerificationResult()).isEqualTo(FakeEvatr.VALID);
    }

    @Test
    void blankOwnVatIdThrows409AndSendsNothing() {
        BrandPartner b = brand();
        assertThatThrownBy(() -> new VatIdVerificationService(evatr.baseUrl(), "").verify(b))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> {
                            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                            assertThat(e.getReason()).isEqualTo("Enunas' eigene USt-IdNr. ist nicht hinterlegt (ENUNAS_VAT_ID) – Prüfung nicht möglich.");
                        });
        assertThat(evatr.calls.get()).isZero();
        assertThat(b.getVatIdVerifiedAt()).isNull();
    }

    @Test
    void blankBrandVatIdThrows409() {
        BrandPartner b = brand();
        b.setVatId(" ");
        assertThatThrownBy(() -> service.verify(b))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> {
                            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                            assertThat(e.getReason()).isEqualTo("Brand hat keine USt-IdNr. hinterlegt.");
                        });
        assertThat(evatr.calls.get()).isZero();
        assertThat(b.getVatIdVerifiedAt()).isNull();
    }

    @Test
    void tryVerifyWithBlankOwnVatIdDoesNotThrow() {
        BrandPartner b = brand();
        assertThatCode(() -> new VatIdVerificationService(evatr.baseUrl(), "").tryVerify(b))
                .doesNotThrowAnyException();
    }

    @Test
    void upstream503Throws502AndStoresNothing() {
        evatr.status = 503;
        evatr.body = "{\"status\":\"evatr-2011\"}";
        BrandPartner b = brand();
        assertThatThrownBy(() -> service.verify(b))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
        assertThat(b.getVatIdVerifiedAt()).isNull();
        assertThat(b.getVatIdVerificationResult()).isNull();
    }

    @Test
    void businessAnswerOn4xxIsStoredAsProof() {
        evatr.status = 404;
        evatr.body = "{\"status\":\"evatr-2001\"}";
        BrandPartner b = brand();
        service.verify(b);
        assertThat(b.getVatIdVerificationResult()).contains("evatr-2001");
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 429})
    void nonBusinessClientErrorThrows502AndStoresNothing(int status) {
        evatr.status = status;
        evatr.body = "{\"message\":\"Too Many Requests\"}";
        BrandPartner b = brand();
        assertThatThrownBy(() -> service.verify(b))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
        assertThat(b.getVatIdVerifiedAt()).isNull();
        assertThat(b.getVatIdVerificationResult()).isNull();
    }
}
