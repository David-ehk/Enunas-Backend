package com.enunas.backend.media.processing;

import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/media")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class MediaAdminController {

    private final ImageProcessingService imageProcessingService;

    /** One-off backfill for images uploaded before server-side processing existed. */
    @PostMapping("/reprocess")
    public ImageProcessingService.ReprocessResult reprocess() {
        return imageProcessingService.reprocessAll();
    }
}
