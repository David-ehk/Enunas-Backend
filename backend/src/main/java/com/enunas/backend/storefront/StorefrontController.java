package com.enunas.backend.storefront;

import com.enunas.backend.storefront.dto.CurationData;
import com.enunas.backend.storefront.dto.RecommendationResponse;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/storefront")
@RequiredArgsConstructor
public class StorefrontController {

    private final CurationService curationService;
    private final RecommendationService recommendationService;

    @GetMapping("/curation")
    public CurationData curation() {
        return curationService.getPublic();
    }

    @GetMapping("/recommendations")
    public ResponseEntity<RecommendationResponse> recommendations(
            @AuthenticationPrincipal User viewer,
            @RequestParam(defaultValue = "8") int size,
            @RequestParam(required = false) Long excludeProductId) {
        RecommendationResponse body = recommendationService.recommend(viewer, size, excludeProductId);
        return body.personalized()
                ? ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(body)
                : ResponseEntity.ok(body);
    }
}
