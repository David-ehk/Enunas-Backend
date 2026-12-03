package com.enunas.backend.business.entry;

import com.enunas.backend.business.entry.dto.EntryHistoryDto;
import com.enunas.backend.business.entry.dto.EntryRequest;
import com.enunas.backend.business.entry.dto.EntryResponse;
import com.enunas.backend.user.User;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.YearMonth;
import java.util.List;

@RestController
@RequestMapping("/admin/business")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class BusinessEntryController {

    private final BusinessEntryService service;

    public record VoidDto(@NotBlank @Size(max = 500) String reason) {}

    @PostMapping("/entries")
    @ResponseStatus(HttpStatus.CREATED)
    public EntryResponse create(@RequestBody EntryRequest request, @AuthenticationPrincipal User admin) {
        return service.create(request, admin.getEmail());
    }

    @GetMapping("/entries")
    public List<EntryResponse> list(@RequestParam(required = false) EntryType type,
                                    @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM") YearMonth from,
                                    @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM") YearMonth to,
                                    @RequestParam(required = false) EntryCategory category,
                                    @RequestParam(required = false) String supplier,
                                    @RequestParam(required = false) String channel,
                                    @RequestParam(required = false) Boolean paidPrivately,
                                    @RequestParam(defaultValue = "false") boolean includeVoided) {
        return service.list(new EntryFilter(type, from, to, category, supplier, channel, paidPrivately, includeVoided));
    }

    @PatchMapping("/entries/{id}")
    public EntryResponse edit(@PathVariable Long id, @RequestBody EntryRequest request,
                              @AuthenticationPrincipal User admin) {
        return service.edit(id, request, admin.getEmail());
    }

    @PostMapping("/entries/{id}/void")
    public EntryResponse voidEntry(@PathVariable Long id, @Valid @RequestBody VoidDto dto,
                                   @AuthenticationPrincipal User admin) {
        return service.voidEntry(id, dto.reason(), admin.getEmail());
    }

    @GetMapping("/entries/{id}/history")
    public List<EntryHistoryDto> history(@PathVariable Long id) {
        return service.history(id);
    }

}
