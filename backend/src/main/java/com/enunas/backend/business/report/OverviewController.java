package com.enunas.backend.business.report;

import com.enunas.backend.business.report.dto.OverviewResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.YearMonth;

@RestController
@RequestMapping("/admin/business")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class OverviewController {

    private final OverviewService service;

    @GetMapping("/overview")
    public OverviewResponse overview(@RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth from,
                                     @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth to) {
        return service.overview(from, to);
    }
}
