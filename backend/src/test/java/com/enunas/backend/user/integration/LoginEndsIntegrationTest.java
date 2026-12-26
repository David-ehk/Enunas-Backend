package com.enunas.backend.user.integration;

import com.enunas.backend.customer.Customer;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.Role;
import com.enunas.backend.user.User;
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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

/** Changing, resetting or setting a password ends every login made before it. */
class LoginEndsIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final String EMAIL = "customer@it.local";

    @MockitoBean
    private EmailService emailService;

    @Value("${security.jwt.secret-key}")
    private String secretKey;

    /** A token as the shop issues it, but at the given time. */
    private String tokenIssuedAt(Instant issuedAt) {
        return Jwts.builder().subject(EMAIL)
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(issuedAt.plus(Duration.ofHours(24))))
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(secretKey)))
                .compact();
    }

    private String loginOfAMinuteAgo() {
        return tokenIssuedAt(Instant.now().minusSeconds(60));
    }

    private ResponseEntity<Map> get(String path, String token) {
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(auth(token)), Map.class);
    }

    private int me(String token) {
        return get("/users/me", token).getStatusCode().value();
    }

    private ResponseEntity<Map> post(String path, String token, Map<String, String> body) {
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, auth(token)), Map.class);
    }

    private ResponseEntity<Map> changePassword(String token) {
        return post("/auth/change-password", token,
                Map.of("currentPassword", "Customer123!", "newPassword", "BrandNewPassword1"));
    }

    @Test
    void changePassword_endsOldLogins_andAnswersWithATokenThatWorksAtOnce() {
        seedCustomer();
        String old = loginOfAMinuteAgo();
        assertThat(me(old)).isEqualTo(200);

        ResponseEntity<Map> changed = changePassword(old);

        assertThat(changed.getStatusCode().value()).isEqualTo(200);
        assertThat(me(old)).isEqualTo(401);
        assertThat(changed.getBody()).containsKeys("token", "expiresIn");
        assertThat(me((String) changed.getBody().get("token"))).isEqualTo(200);
    }

    @Test
    void changePassword_withWrongCurrentPassword_keepsTheLogin() {
        seedCustomer();
        String token = loginOfAMinuteAgo();

        post("/auth/change-password", token,
                Map.of("currentPassword", "TotallyWrong1", "newPassword", "BrandNewPassword1"));

        assertThat(me(token)).isEqualTo(200);
    }

    @Test
    void resetPassword_endsOldLogins_andANewLoginWorksAtOnce() {
        seedCustomer();
        String old = loginOfAMinuteAgo();
        rest.postForEntity("/auth/forgot-password", Map.of("email", EMAIL), Void.class);
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendPasswordResetEmail(eq(EMAIL), code.capture());

        rest.postForEntity("/auth/reset-password",
                Map.of("email", EMAIL, "token", code.getValue(), "newPassword", "BrandNewPassword1"), Void.class);

        assertThat(me(old)).isEqualTo(401);
        assertThat(me(login(EMAIL, "BrandNewPassword1"))).isEqualTo(200);
    }

    @Test
    void setPassword_endsOldLogins_andAnswersWithATokenThatWorksAtOnce() {
        User user = userRepository.save(User.builder().email(EMAIL).password(null).role(Role.CUSTOMER)
                .enabled(true).adminApproved(true).build());
        customerRepository.save(Customer.builder().user(user).build());
        String old = loginOfAMinuteAgo();

        ResponseEntity<Map> set = post("/auth/set-password", old, Map.of("newPassword", "BrandNewPassword1"));

        assertThat(set.getStatusCode().value()).isEqualTo(200);
        assertThat(me(old)).isEqualTo(401);
        assertThat(set.getBody()).containsKeys("token", "expiresIn");
        assertThat(me((String) set.getBody().get("token"))).isEqualTo(200);
    }

    @Test
    void endedLogin_isAnsweredLikeAnExpiredOne_onProtectedAndPublicPages() {
        seedCustomer();
        String expired = tokenIssuedAt(Instant.now().minus(Duration.ofHours(25)));
        String old = loginOfAMinuteAgo();
        changePassword(old);

        for (String path : new String[]{"/users/me", "/products"}) {
            ResponseEntity<Map> forExpired = get(path, expired);
            ResponseEntity<Map> forOld = get(path, old);
            assertThat(forExpired.getStatusCode().value()).as(path).isEqualTo(401);
            assertThat(forOld.getStatusCode().value()).as(path).isEqualTo(401);
            assertThat(forOld.getBody().get("message")).as(path).isEqualTo(forExpired.getBody().get("message"));
        }
    }

    /** The database holds the real point in time, whole seconds, whatever zone a clock shows. */
    @Test
    void theSecondOfTheChangeIsTheLimit() {
        seedCustomer();
        long before = Instant.now().getEpochSecond();
        changePassword(loginOfAMinuteAgo());
        long after = Instant.now().getEpochSecond();

        long limit = jdbc.queryForObject(
                "SELECT extract(epoch FROM tokens_valid_from)::bigint FROM users WHERE email = ?", Long.class, EMAIL);

        assertThat(limit).isBetween(before, after);
        assertThat(me(tokenIssuedAt(Instant.ofEpochSecond(limit)))).isEqualTo(200);
        assertThat(me(tokenIssuedAt(Instant.ofEpochSecond(limit - 1)))).isEqualTo(401);
    }

    @Test
    void disabledAccount_losesItsLogin() {
        seedCustomer();
        String token = loginOfAMinuteAgo();
        jdbc.update("UPDATE users SET enabled = false WHERE email = ?", EMAIL);

        assertThat(me(token)).isEqualTo(401);
    }
}
