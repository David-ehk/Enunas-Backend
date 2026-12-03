package com.enunas.backend.business.report;

import com.enunas.backend.business.report.dto.TotalsResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/business")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class TotalsController {

    private final TotalsService service;

    @GetMapping("/totals")
    public TotalsResponse totals() {
        return service.totals();
    }
}
