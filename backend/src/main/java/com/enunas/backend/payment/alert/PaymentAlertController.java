package com.enunas.backend.payment.alert;

import com.enunas.backend.user.User;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/admin/payment-alerts")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class PaymentAlertController {

    private final PaymentAlertService alertService;

    public record ResolveDto(@NotBlank @Size(max = 500) String note) {}

    @GetMapping
    public List<PaymentAlertDto> open() {
        return alertService.openAlerts();
    }

    @PostMapping("/{id}/resolve")
    public PaymentAlertDto resolve(@PathVariable Long id, @Valid @RequestBody ResolveDto dto,
                                   @AuthenticationPrincipal User admin) {
        return alertService.resolve(id, dto.note(), admin.getEmail());
    }
}
