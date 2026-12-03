package com.enunas.backend.business.export;

import com.enunas.backend.business.entry.EntryCategory;
import com.enunas.backend.business.entry.EntryFilter;
import com.enunas.backend.business.entry.EntryType;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
public class ExportController {

    private final MonthlyExportService service;

    @GetMapping("/entries.csv")
    public ResponseEntity<String> entriesCsv(@RequestParam(required = false) EntryType type,
                                             @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM") YearMonth from,
                                             @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM") YearMonth to,
                                             @RequestParam(required = false) EntryCategory category,
                                             @RequestParam(required = false) String supplier,
                                             @RequestParam(required = false) String channel,
                                             @RequestParam(required = false) Boolean paidPrivately,
                                             @RequestParam(defaultValue = "false") boolean includeVoided) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, "text/csv; charset=UTF-8")
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"entries.csv\"")
                .body(service.entriesCsv(
                        new EntryFilter(type, from, to, category, supplier, channel, paidPrivately, includeVoided)));
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"business-" + month + ".zip\"")
                .body(service.zip(month));
    }
}
