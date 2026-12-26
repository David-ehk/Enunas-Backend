package com.enunas.backend.user;

import com.enunas.backend.user.dto.ChangePasswordDto;
import com.enunas.backend.user.dto.ForgotPasswordRequestDto;
import com.enunas.backend.user.dto.GoogleAuthDto;
import com.enunas.backend.user.dto.LoginResponseDto;
import com.enunas.backend.user.dto.LoginUserDto;
import com.enunas.backend.user.dto.RegisterUserDto;
import com.enunas.backend.user.dto.ResetPasswordDto;
import com.enunas.backend.user.dto.SetPasswordDto;
import com.enunas.backend.user.dto.UserResponseDto;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthenticationService authenticationService;
    private final JwtService jwtService;
    private final UserRepository userRepository;
    private final GoogleTokenVerifier googleTokenVerifier;

    /** Customer signup. Brand-partner applications go to POST /brandpartner/apply. */
    @PostMapping("/signup")
    public ResponseEntity<UserResponseDto> signup(@Valid @RequestBody RegisterUserDto dto) {
        User user = authenticationService.signup(dto);
        return ResponseEntity.ok(UserResponseDto.from(user));
    }

    @PostMapping("/login")
    public ResponseEntity<LoginResponseDto> login(@Valid @RequestBody LoginUserDto dto) {
        User user = authenticationService.login(dto);
        return issueToken(user);
    }

    @PostMapping("/google")
    public ResponseEntity<LoginResponseDto> loginWithGoogle(@Valid @RequestBody GoogleAuthDto dto) {
        GoogleTokenPayload payload = googleTokenVerifier.verify(dto.getIdToken());
        User user = authenticationService.loginWithGoogle(payload);
        return issueToken(user);
    }

    private ResponseEntity<LoginResponseDto> issueToken(User user) {
        Map<String, Object> extraClaims = new HashMap<>();
        extraClaims.put("role", user.getRole().name());

        String token = jwtService.generateToken(extraClaims, user);
        return ResponseEntity.ok(LoginResponseDto.builder()
                .token(token)
                .expiresIn(jwtService.getExpirationTime())
                .build());
    }

    /** Ends every login of the account, this one too: the caller goes on with the token in the answer. */
    @PostMapping("/change-password")
    public ResponseEntity<LoginResponseDto> changePassword(
            @Valid @RequestBody ChangePasswordDto dto,
            Authentication authentication) {
        User currentUser = userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        authenticationService.changePassword(currentUser, dto);
        return issueToken(currentUser);
    }

    @PostMapping("/set-password")
    public ResponseEntity<LoginResponseDto> setPassword(
            @Valid @RequestBody SetPasswordDto dto,
            Authentication authentication) {
        User currentUser = userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        authenticationService.setPassword(currentUser, dto);
        return issueToken(currentUser);
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<Void> forgotPassword(@Valid @RequestBody ForgotPasswordRequestDto dto) {
        authenticationService.forgotPassword(dto);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/reset-password")
    public ResponseEntity<Void> resetPassword(@Valid @RequestBody ResetPasswordDto dto) {
        authenticationService.resetPassword(dto);
        return ResponseEntity.ok().build();
    }
}
