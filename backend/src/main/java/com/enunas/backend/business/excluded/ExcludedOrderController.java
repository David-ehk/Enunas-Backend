package com.enunas.backend.business.excluded;

import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/admin/business/excluded-orders")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class ExcludedOrderController {

    public record ExcludeRequest(Long orderId, String reason) {}

    private final ExcludedOrderService service;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ExcludedOrderDto exclude(@RequestBody ExcludeRequest request, @AuthenticationPrincipal User admin) {
        return service.exclude(request.orderId(), request.reason(), admin.getEmail());
    }

    @GetMapping
    public List<ExcludedOrderDto> list() {
        return service.list();
    }

    @DeleteMapping("/{orderId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restore(@PathVariable Long orderId, @AuthenticationPrincipal User admin) {
        service.restore(orderId, admin.getEmail());
    }
}
