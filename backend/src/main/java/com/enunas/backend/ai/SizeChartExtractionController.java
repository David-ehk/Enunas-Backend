package com.enunas.backend.ai;

import com.enunas.backend.brandpartner.BrandPartnerRepository;
import com.enunas.backend.product.ProductEditAccess;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/brandpartner/size-charts/extract")
@RequiredArgsConstructor
@PreAuthorize("hasRole('BRAND_PARTNER')")
public class SizeChartExtractionController {

    private final SizeChartExtractionService service;
    private final BrandPartnerRepository brandPartnerRepository;

    public record TextDto(String text) {}

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public SizeChartDraftDto fromUpload(@RequestPart(name = "file", required = false) MultipartFile file,
                                        @RequestParam(name = "text", required = false) String text,
                                        @AuthenticationPrincipal User user) {
        ProductEditAccess.requireNotSuspended(brandPartnerRepository.requireByUser(user));
        return service.extract(user, file, text);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public SizeChartDraftDto fromText(@RequestBody TextDto dto, @AuthenticationPrincipal User user) {
        ProductEditAccess.requireNotSuspended(brandPartnerRepository.requireByUser(user));
        return service.extract(user, null, dto.text());
    }
}
