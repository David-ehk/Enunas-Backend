package com.enunas.backend.business.recurring;

import com.enunas.backend.business.entry.dto.EntryResponse;
import com.enunas.backend.business.recurring.dto.ConfirmRequest;
import com.enunas.backend.business.recurring.dto.RecurringCostRequest;
import com.enunas.backend.business.recurring.dto.RecurringCostResponse;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/admin/business")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class RecurringCostController {

    private final RecurringCostService service;

    @PostMapping("/recurring-costs")
    @ResponseStatus(HttpStatus.CREATED)
    public RecurringCostResponse create(@RequestBody RecurringCostRequest request, @AuthenticationPrincipal User admin) {
        return RecurringCostResponse.from(service.create(request, admin.getEmail()));
    }

    @GetMapping("/recurring-costs")
    public List<RecurringCostResponse> list() {
        return service.list().stream().map(RecurringCostResponse::from).toList();
    }

    @GetMapping("/suppliers")
    public List<String> suppliers() {
        return service.suppliers();
    }

    @PatchMapping("/recurring-costs/{id}")
    public RecurringCostResponse update(@PathVariable Long id, @RequestBody RecurringCostRequest request) {
        return RecurringCostResponse.from(service.update(id, request));
    }

    @PostMapping("/recurring-costs/{id}/confirm")
    @ResponseStatus(HttpStatus.CREATED)
    public EntryResponse confirm(@PathVariable Long id, @RequestBody ConfirmRequest request,
                                 @AuthenticationPrincipal User admin) {
        return service.confirm(id, request, admin.getEmail());
    }
}
