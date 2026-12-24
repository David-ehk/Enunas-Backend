package com.enunas.backend.media;

import com.enunas.backend.media.dto.*;
import com.enunas.backend.user.User;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/products/{productId}/media")
@RequiredArgsConstructor
public class MediaController {

    private final MediaService mediaService;

    @PostMapping("/upload-url")
    @PreAuthorize("hasRole('BRAND_PARTNER')")
    public ResponseEntity<PresignUploadResponseDto> presignUpload(
            @PathVariable Long productId,
            @Valid @RequestBody PresignUploadRequestDto dto,
            @AuthenticationPrincipal User owner) {
        return ResponseEntity.ok(mediaService.presignUpload(productId, dto, owner));
    }

    @PostMapping("/images")
    @PreAuthorize("hasRole('BRAND_PARTNER')")
    public ResponseEntity<ProductImageResponseDto> addImage(
            @PathVariable Long productId,
            @Valid @RequestBody ProductImageDto dto,
            @AuthenticationPrincipal User owner) {
        return ResponseEntity.status(HttpStatus.CREATED).body(mediaService.addImage(productId, dto, owner));
    }

    // Public storefront read (no auth — see SecurityConfiguration GET /products/**)
    @GetMapping("/images")
    public ResponseEntity<List<ProductImageResponseDto>> getImages(
            @PathVariable Long productId,
            @RequestParam(required = false) Long colorId,
            @AuthenticationPrincipal User viewer) {
        return ResponseEntity.ok(mediaService.getImages(productId, colorId, viewer));
    }

    @PatchMapping("/images/{imageId}")
    @PreAuthorize("hasRole('BRAND_PARTNER')")
    public ResponseEntity<ProductImageResponseDto> updateImage(
            @PathVariable Long productId,
            @PathVariable Long imageId,
            @Valid @RequestBody UpdateProductImageDto dto,
            @AuthenticationPrincipal User owner) {
        return ResponseEntity.ok(mediaService.updateImage(productId, imageId, dto, owner));
    }

    @DeleteMapping("/images/{imageId}")
    @PreAuthorize("hasRole('BRAND_PARTNER')")
    public ResponseEntity<Void> deleteImage(
            @PathVariable Long productId,
            @PathVariable Long imageId,
            @AuthenticationPrincipal User owner) {
        mediaService.deleteImage(imageId, owner);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/videos")
    @PreAuthorize("hasRole('BRAND_PARTNER')")
    public ResponseEntity<ProductVideoResponseDto> addVideo(
            @PathVariable Long productId,
            @Valid @RequestBody ProductVideoDto dto,
            @AuthenticationPrincipal User owner) {
        return ResponseEntity.status(HttpStatus.CREATED).body(mediaService.addVideo(productId, dto, owner));
    }

    @GetMapping("/videos")
    public ResponseEntity<List<ProductVideoResponseDto>> getVideos(
            @PathVariable Long productId,
            @AuthenticationPrincipal User viewer) {
        return ResponseEntity.ok(mediaService.getVideos(productId, viewer));
    }

    @DeleteMapping("/videos/{videoId}")
    @PreAuthorize("hasRole('BRAND_PARTNER')")
    public ResponseEntity<Void> deleteVideo(
            @PathVariable Long productId,
            @PathVariable Long videoId,
            @AuthenticationPrincipal User owner) {
        mediaService.deleteVideo(videoId, owner);
        return ResponseEntity.noContent().build();
    }
}
