package com.enunas.backend.tax;

import com.enunas.backend.common.Csv;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** GET /admin/tax/pstg-report?year=2026&format=csv|json (admin only). */
@RestController
@RequestMapping("/admin/tax")
@RequiredArgsConstructor
public class PsttgReportController {

    private final PsttgReportService reportService;

    @GetMapping("/pstg-report")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<?> report(@RequestParam int year, @RequestParam(defaultValue = "json") String format) {
        List<PsttgReportRowDto> rows = reportService.report(year);
        if ("csv".equalsIgnoreCase(format)) {
            String csv = Csv.toCsv(PsttgReportRowDto.csvHeader(),
                    rows.stream().map(PsttgReportRowDto::toCsvRow).toList());
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_TYPE, "text/csv; charset=UTF-8")
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"pstg-report-" + year + ".csv\"")
                    .body(csv);
        }
        return ResponseEntity.ok(rows);
    }
}
