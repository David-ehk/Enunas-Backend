package com.enunas.backend.sizechart;

import com.enunas.backend.sizechart.dto.SizeChartRequestDto;
import com.enunas.backend.sizechart.dto.SizeChartResponseDto;
import com.enunas.backend.user.User;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/brandpartner/size-charts")
@RequiredArgsConstructor
// The /brandpartner/** URL rule also lets admins through, and an admin has no brand.
@PreAuthorize("hasRole('BRAND_PARTNER')")
public class SizeChartController {

    private final SizeChartService service;

    @GetMapping
    public List<SizeChartResponseDto> list(@AuthenticationPrincipal User user) {
        return service.list(user);
    }

    @GetMapping("/{id}")
    public SizeChartResponseDto get(@PathVariable Long id, @AuthenticationPrincipal User user) {
        return service.get(user, id);
    }

    @PostMapping
    public SizeChartResponseDto create(@Valid @RequestBody SizeChartRequestDto dto,
                                       @AuthenticationPrincipal User user) {
        return service.create(user, dto);
    }

    @PutMapping("/{id}")
    public SizeChartResponseDto update(@PathVariable Long id, @Valid @RequestBody SizeChartRequestDto dto,
                                       @AuthenticationPrincipal User user) {
        return service.update(user, id, dto);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id, @AuthenticationPrincipal User user) {
        service.delete(user, id);
        return ResponseEntity.noContent().build();
    }
}
