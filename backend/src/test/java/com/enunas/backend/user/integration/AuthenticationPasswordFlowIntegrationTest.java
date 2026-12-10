package com.enunas.backend.user.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.User;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * End-to-end coverage for /auth/reset-password and /auth/change-password. Before this test class,
 * NEITHER endpoint had ANY test coverage in this codebase — not unit, not integration. (Contrast
 * /auth/set-password, which already had a real happy-path test in GoogleAuthIntegrationTest.) Same
 * class of gap as the brand-verification bug: code that reads correctly but was never actually
 * proven to work by execution. These tests drive the real HTTP endpoints end-to-end, including
 * logging in with the new password afterward to prove the change is real, not just that a 200 came
 * back.
 */
class AuthenticationPasswordFlowIntegrationTest extends AbstractDiscountIntegrationTest {

    @MockitoBean
    private EmailService emailService;

    // ===== /auth/reset-password =====

    private static final String EMAIL = "customer@it.local";

    /** Requests a reset and returns the plain code from the (mocked) reset email. */
    private String requestResetCode() {
        rest.exchange("/auth/forgot-password", HttpMethod.POST, new HttpEntity<>(Map.of("email", EMAIL)), Void.class);
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(emailService, atLeastOnce()).sendPasswordResetEmail(eq(EMAIL), code.capture());
        return code.getValue();
    }

    private ResponseEntity<Map> reset(String email, String code, String newPassword) {
        return rest.exchange("/auth/reset-password", HttpMethod.POST,
                new HttpEntity<>(Map.of("email", email, "token", code, "newPassword", newPassword)), Map.class);
    }

    @Test
    void resetPassword_withTheRealCode_succeeds_andTheNewPasswordWorksForLogin() {
        seedCustomer(); // customer@it.local / Customer123!
        String code = requestResetCode();

        assertThat(reset(EMAIL, code, "BrandNewPassword1").getStatusCode().value()).isEqualTo(200);

        assertThat(login(EMAIL, "BrandNewPassword1")).isNotNull();
        ResponseEntity<Map> oldPasswordResp = rest.exchange("/auth/login", HttpMethod.POST,
                new HttpEntity<>(Map.of("email", EMAIL, "password", "Customer123!")), Map.class);
        assertThat(oldPasswordResp.getStatusCode().value()).isEqualTo(401);

        User user = userRepository.findByEmail(EMAIL).orElseThrow();
        assertThat(user.getPasswordResetToken()).isNull(); // single-use: cleared after success
        assertThat(user.getPasswordResetExpiresAt()).isNull();
    }

    @Test
    void resetCode_isStoredOnlyAsAHash() {
        seedCustomer();
        String code = requestResetCode();

        assertThat(userRepository.findByEmail(EMAIL).orElseThrow().getPasswordResetToken())
                .isNotNull().isNotEqualTo(code);
    }

    @Test
    void resetPassword_withAWrongCode_isRejected() {
        seedCustomer();
        String code = requestResetCode();
        String wrong = code.equals("000000") ? "000001" : "000000";

        assertThat(reset(EMAIL, wrong, "BrandNewPassword1").getStatusCode().value()).isEqualTo(400);
        assertThat(login(EMAIL, "Customer123!")).isNotNull(); // original password untouched
    }

    @Test
    void resetPassword_withTheRightCodeButAnotherAccountsEmail_isRejected() {
        seedCustomer();
        String code = requestResetCode();

        assertThat(reset("someone-else@it.local", code, "BrandNewPassword1").getStatusCode().value()).isEqualTo(400);
        assertThat(login(EMAIL, "Customer123!")).isNotNull();
    }

    @Test
    void resetCode_isBurnedAfterFiveWrongTries_evenTheRightCodeFailsAfterwards() {
        seedCustomer();
        String code = requestResetCode();
        String wrong = code.equals("000000") ? "000001" : "000000";
        for (int i = 0; i < 5; i++) {
            assertThat(reset(EMAIL, wrong, "BrandNewPassword1").getStatusCode().value()).isEqualTo(400);
        }

        assertThat(reset(EMAIL, code, "BrandNewPassword1").getStatusCode().value()).isEqualTo(400);
        assertThat(login(EMAIL, "Customer123!")).isNotNull();
    }

    @Test
    void forgotPassword_forAnUnknownEmail_answers200_andSendsNothing() {
        ResponseEntity<Void> resp = rest.exchange("/auth/forgot-password", HttpMethod.POST,
                new HttpEntity<>(Map.of("email", "nobody@example.de")), Void.class);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        verify(emailService, never()).sendPasswordResetEmail(any(), any());
    }

    @Test
    void forgotPassword_again_replacesTheCode_oldCodeNoLongerWorks() {
        seedCustomer();
        String a = requestResetCode();
        String wrong = a.equals("000000") ? "000001" : "000000";
        reset(EMAIL, wrong, "BrandNewPassword1"); // burn one try so the counter reset is observable
        assertThat(userRepository.findByEmail(EMAIL).orElseThrow().getPasswordResetAttempts()).isEqualTo(1);

        String b = requestResetCode();
        while (b.equals(a)) { // 6-digit codes can collide; ask again until different
            b = requestResetCode();
        }
        assertThat(userRepository.findByEmail(EMAIL).orElseThrow().getPasswordResetAttempts()).isZero();

        assertThat(reset(EMAIL, a, "BrandNewPassword1").getStatusCode().value()).isEqualTo(400);
        assertThat(reset(EMAIL, b, "BrandNewPassword1").getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void resetPassword_withAnExpiredCode_isRejected_passwordUnchanged() {
        seedCustomer();
        String code = requestResetCode();
        // Backdate the expiry directly — same technique AbstractDiscountIntegrationTest uses to
        // avoid waiting out a real 15-minute window (see releaseAllPending).
        jdbc.update("UPDATE users SET password_reset_expires_at = ? WHERE email = ?",
                LocalDateTime.now().minusMinutes(1), EMAIL);

        assertThat(reset(EMAIL, code, "BrandNewPassword1").getStatusCode().value()).isEqualTo(400);
        assertThat(login(EMAIL, "Customer123!")).isNotNull(); // original password untouched
    }

    // ===== /auth/change-password =====

    @Test
    void changePassword_withCorrectCurrentPassword_succeeds_andTheNewPasswordWorksForLogin() {
        seedCustomer(); // customer@it.local / Customer123!
        String token = login("customer@it.local", "Customer123!");

        ResponseEntity<Void> changeResp = rest.exchange("/auth/change-password", HttpMethod.POST,
                new HttpEntity<>(Map.of("currentPassword", "Customer123!", "newPassword", "BrandNewPassword1"),
                        auth(token)),
                Void.class);
        assertThat(changeResp.getStatusCode().value()).isEqualTo(200);

        assertThat(login("customer@it.local", "BrandNewPassword1")).isNotNull();
        ResponseEntity<Map> oldPasswordResp = rest.exchange("/auth/login", HttpMethod.POST,
                new HttpEntity<>(Map.of("email", "customer@it.local", "password", "Customer123!")), Map.class);
        assertThat(oldPasswordResp.getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void changePassword_withWrongCurrentPassword_isRejected_passwordUnchanged() {
        seedCustomer(); // customer@it.local / Customer123!
        String token = login("customer@it.local", "Customer123!");

        ResponseEntity<Map> resp = rest.exchange("/auth/change-password", HttpMethod.POST,
                new HttpEntity<>(Map.of("currentPassword", "TotallyWrongPassword1", "newPassword", "BrandNewPassword1"),
                        auth(token)),
                Map.class);

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(login("customer@it.local", "Customer123!")).isNotNull(); // original password untouched
    }
}
