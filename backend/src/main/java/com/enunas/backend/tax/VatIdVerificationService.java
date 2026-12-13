package com.enunas.backend.tax;

import com.enunas.backend.brandpartner.BrandPartner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Qualified VAT-ID confirmation (company name, postal code, city, street vs. USt-IdNr.) against the
 * BZSt eVatR REST interface, "eVATR API" OpenAPI v1.2.3 (live since 2025-07-01, replaces the
 * XML-RPC interface). Spec: https://api.evatr.vies.bzst.de/api-docs, base
 * https://api.evatr.vies.bzst.de/app, {@code POST /v1/abfrage} with JSON
 * {anfragendeUstid, angefragteUstid, firmenname, strasse, plz, ort}; the answer carries
 * {status, ergFirmenname, ergStrasse, ergPlz, ergOrt} with per-field A/B/C/D match letters.
 * Business answers arrive as 200 or 4xx with that JSON body (they carry {@code status}) and are kept
 * raw as proof; 5xx, network errors and 4xx without {@code status} (401/403/429, malformed request)
 * are not answers and store nothing.
 * TODO(verify-evatr): endpoint, body and answer shape confirmed from the published OpenAPI summary
 * only; not yet exercised against the live service (needs ENUNAS_VAT_ID).
 */
@Slf4j
@Service
public class VatIdVerificationService {

    private final RestClient client;
    private final String ownVatId;
    private final boolean enabled;

    public VatIdVerificationService(@Value("${app.tax.evatr-base-url}") String baseUrl,
                                    @Value("${app.tax.own-vat-id:}") String ownVatId) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(10));
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        this.ownVatId = ownVatId;
        this.enabled = ownVatId != null && !ownVatId.isBlank();
        if (!enabled) {
            log.warn("VAT-ID verification disabled: app.tax.own-vat-id (ENUNAS_VAT_ID) is blank");
        }
    }

    /**
     * Checks the brand's VAT ID and stores timestamp + raw answer on the (managed) entity; the
     * caller persists.
     *
     * @throws ResponseStatusException 409 when Enunas' own or the brand's VAT ID is blank (nothing sent or stored)
     * @throws ResponseStatusException 502 when the service cannot be reached or gives no business answer (nothing stored)
     */
    public void verify(BrandPartner brand) {
        if (!enabled) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Enunas' eigene USt-IdNr. ist nicht hinterlegt (ENUNAS_VAT_ID) – Prüfung nicht möglich.");
        }
        if (brand.getVatId() == null || brand.getVatId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Brand hat keine USt-IdNr. hinterlegt.");
        }
        Map<String, String> request = new LinkedHashMap<>();
        request.put("anfragendeUstid", ownVatId);
        request.put("angefragteUstid", brand.getVatId());
        putIfPresent(request, "firmenname", brand.getLegalName());
        putIfPresent(request, "strasse", brand.getAddressStreet());
        putIfPresent(request, "plz", brand.getAddressPostalCode());
        putIfPresent(request, "ort", brand.getAddressCity());
        try {
            ResponseEntity<String> res = client.post().uri("/v1/abfrage").body(request).retrieve()
                    .onStatus(s -> s.is4xxClientError(), (req, r) -> { })
                    .toEntity(String.class);
            String answer = res.getBody();
            if (res.getStatusCode().is4xxClientError() && (answer == null || !answer.contains("\"status\""))) {
                throw new RestClientException("HTTP " + res.getStatusCode().value() + " without business answer");
            }
            brand.setVatIdVerifiedAt(Instant.now());
            brand.setVatIdVerificationResult(answer);
        } catch (RestClientException e) {
            log.warn("eVatR call failed for brand {}: {}", brand.getId(), e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "VAT-ID verification service is not available right now");
        }
    }

    /** Fire-and-forget variant for flows that must never fail on the eVatR (approval, profile edits). */
    public void tryVerify(BrandPartner brand) {
        try {
            verify(brand);
        } catch (ResponseStatusException e) {
            // 409 (missing VAT ID) is expected and silent; 502 is logged in verify(). The admin can re-run POST /admin/brands/{id}/verify-vat-id
        }
    }

    private static void putIfPresent(Map<String, String> m, String key, String value) {
        if (value != null && !value.isBlank()) m.put(key, value);
    }
}
