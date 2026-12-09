package com.enunas.backend.sizechart;

import com.enunas.backend.sizechart.dto.SizeChartResponseDto;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/admin/size-charts")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminSizeChartController {

    private final SizeChartService service;

    @GetMapping
    public Page<SizeChartResponseDto> list(@RequestParam(required = false) Long brandId,
                                           @PageableDefault(size = 50, sort = "id") Pageable pageable) {
        return service.adminList(brandId, pageable);
    }
}
