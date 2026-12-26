package com.enunas.backend.user.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.User;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Customer signup never proves the email, so a stranger can prepare an account on somebody else's
 * address. The first Google login proves the address: from then on only that person gets in.
 */
class GoogleLinkPreparedAccountIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final String EMAIL = "customer@it.local";

    @MockitoBean
    private GoogleIdTokenVerifier googleIdTokenVerifier;

    @MockitoBean
    private EmailService emailService;

    @Value("${security.jwt.secret-key}")
    private String secretKey;

    private String loginOfAMinuteAgo(String email) {
        Instant issuedAt = Instant.now().minusSeconds(60);
        return Jwts.builder().subject(email)
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(issuedAt.plus(Duration.ofHours(24))))
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(secretKey)))
                .compact();
    }

    private ResponseEntity<Map> googleLogin(String email) throws Exception {
        GoogleIdToken.Payload payload = new GoogleIdToken.Payload();
        payload.setSubject("sub-" + email);
        payload.setEmail(email);
        payload.setEmailVerified(true);
        GoogleIdToken idToken = mock(GoogleIdToken.class);
        when(idToken.getPayload()).thenReturn(payload);
        when(googleIdTokenVerifier.verify("google-token")).thenReturn(idToken);
        return rest.postForEntity("/auth/google", Map.of("idToken", "google-token"), Map.class);
    }

    private int passwordLogin(String email, String password) {
        return rest.postForEntity("/auth/login", Map.of("email", email, "password", password), Map.class)
                .getStatusCode().value();
    }

    private int me(String token) {
        return rest.exchange("/users/me", HttpMethod.GET, new HttpEntity<>(auth(token)), Map.class)
                .getStatusCode().value();
    }

    private String resetCode() {
        rest.postForEntity("/auth/forgot-password", Map.of("email", EMAIL), Void.class);
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(emailService, org.mockito.Mockito.atLeastOnce()).sendPasswordResetEmail(eq(EMAIL), code.capture());
        return code.getValue();
    }

    private int reset(String code) {
        return rest.postForEntity("/auth/reset-password",
                Map.of("email", EMAIL, "token", code, "newPassword", "MyOwnPassword1"), Map.class)
                .getStatusCode().value();
    }

    @Test
    void firstGoogleLogin_locksOutWhoeverKnewThePassword() throws Exception {
        seedCustomer();
        String strangersToken = loginOfAMinuteAgo(EMAIL);
        assertThat(me(strangersToken)).isEqualTo(200);

        ResponseEntity<Map> google = googleLogin(EMAIL);

        assertThat(google.getStatusCode().value()).isEqualTo(200);
        assertThat(me((String) google.getBody().get("token"))).isEqualTo(200);
        assertThat(passwordLogin(EMAIL, "Customer123!")).isEqualTo(401);
        assertThat(me(strangersToken)).isEqualTo(401);
    }

    @Test
    void firstGoogleLogin_keepsAddresses_butNoneIsTheDefault() throws Exception {
        seedCustomer();
        rest.postForEntity("/customer/addresses", new HttpEntity<>(Map.of(
                "firstName", "Fremde", "lastName", "Person", "street", "Torstraße", "houseNumber", "44",
                "postalCode", "10119", "city", "Berlin", "country", "DE"), auth(loginOfAMinuteAgo(EMAIL))), Map.class);
        assertThat(defaults()).containsExactly(true);

        googleLogin(EMAIL);

        assertThat(defaults()).containsExactly(false);
    }

    private List<Boolean> defaults() {
        return jdbc.queryForList("SELECT is_default FROM user_addresses", Boolean.class);
    }

    @Test
    void firstGoogleLogin_clearsAnOpenResetCode_andANewOneSetsAPasswordAgain() throws Exception {
        seedCustomer();
        String openCode = resetCode();

        googleLogin(EMAIL);

        assertThat(reset(openCode)).isEqualTo(400);
        assertThat(reset(resetCode())).isEqualTo(200);
        assertThat(passwordLogin(EMAIL, "MyOwnPassword1")).isEqualTo(200);
    }

    @Test
    void customerIsToldOnce_andTheNextGoogleLoginChangesNothing() throws Exception {
        seedCustomer();
        googleLogin(EMAIL);
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendHtmlEmail(eq(EMAIL), any(), html.capture());
        assertThat(html.getValue()).contains("Passwort vergessen");

        reset(resetCode());
        googleLogin(EMAIL);

        assertThat(passwordLogin(EMAIL, "MyOwnPassword1")).isEqualTo(200);
        verify(emailService).sendHtmlEmail(eq(EMAIL), any(), any());
    }

    @Test
    void aFailingMail_doesNotStopTheLoginOrTheProtection() throws Exception {
        seedCustomer();
        doThrow(new RuntimeException("smtp down")).when(emailService).sendHtmlEmail(any(), any(), any());

        assertThat(googleLogin(EMAIL).getStatusCode().value()).isEqualTo(200);
        assertThat(passwordLogin(EMAIL, "Customer123!")).isEqualTo(401);
    }

    @Test
    void brandKeepsItsPasswordAndLogin() throws Exception {
        User brand = seedBrand("Acme", "acme", "0.20").user();
        String token = loginOfAMinuteAgo(brand.getEmail());

        assertThat(googleLogin(brand.getEmail()).getStatusCode().value()).isEqualTo(200);

        assertThat(passwordLogin(brand.getEmail(), "Brand123!")).isEqualTo(200);
        assertThat(me(token)).isEqualTo(200);
        verify(emailService, never()).sendHtmlEmail(any(), any(), any());
    }

    @Test
    void changePassword_withoutAPassword_isRefusedCleanly() throws Exception {
        String token = (String) googleLogin("googleonly@example.com").getBody().get("token");

        ResponseEntity<Map> resp = rest.exchange("/auth/change-password", HttpMethod.POST,
                new HttpEntity<>(Map.of("currentPassword", "anything1", "newPassword", "BrandNewPassword1"), auth(token)),
                Map.class);

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
    }
}
