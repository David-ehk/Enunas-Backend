package com.enunas.backend.withdrawal;

import com.enunas.backend.user.User;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequiredArgsConstructor
public class WithdrawalController {

    private final WithdrawalService withdrawalService;

    @PostMapping("/public/withdrawals/lookup")
    public WithdrawalLookupDto lookup(@Valid @RequestBody WithdrawalLookupRequestDto dto) {
        return withdrawalService.lookup(dto);
    }

    @PostMapping("/public/withdrawals")
    @ResponseStatus(HttpStatus.CREATED)
    public WithdrawalReceiptDto submit(@Valid @RequestBody WithdrawalRequestDto dto, HttpServletRequest request) {
        return withdrawalService.submit(dto, request.getRemoteAddr());
    }

    @GetMapping("/admin/withdrawals")
    public Page<WithdrawalSummaryDto> list(@PageableDefault(size = 50) Pageable pageable) {
        return withdrawalService.list(pageable);
    }

    /** Refunds the chosen open items via Mollie; without the brand's answer only when the admin insists. */
    @PostMapping("/admin/withdrawals/{declarationId}/refund")
    public WithdrawalSummaryDto refund(@PathVariable Long declarationId,
                                       @Valid @RequestBody WithdrawalRefundRequestDto dto,
                                       @AuthenticationPrincipal User admin) {
        return withdrawalService.refund(declarationId, dto, admin);
    }

    /** Controller-local so it wins over GlobalExceptionHandler's catch-all; same body shape plus {@code items}. */
    @ExceptionHandler(WithdrawalNotPossibleException.class)
    ResponseEntity<Map<String, Object>> notPossible(WithdrawalNotPossibleException ex, HttpServletRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", LocalDateTime.now());
        body.put("status", 409);
        body.put("error", "Conflict");
        body.put("code", ex.items().get(0).reasonNotWithdrawable().name());
        body.put("message", ex.getMessage());
        body.put("path", request.getRequestURI());
        body.put("items", ex.items());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }
}
