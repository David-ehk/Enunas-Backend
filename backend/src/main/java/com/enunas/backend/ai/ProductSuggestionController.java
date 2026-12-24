package com.enunas.backend.ai;

import com.enunas.backend.brandpartner.BrandPartnerRepository;
import com.enunas.backend.product.Gender;
import com.enunas.backend.product.ProductCategory;
import com.enunas.backend.product.ProductEditAccess;
import com.enunas.backend.user.User;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Type-ahead for the product form, in the manner of address autocomplete: the brand types a few words,
 * picks a suggestion, and the name and description fields are filled. Nothing is saved.
 */
@RestController
@RequestMapping("/brandpartner/product-suggestions")
@RequiredArgsConstructor
@PreAuthorize("hasRole('BRAND_PARTNER')")
public class ProductSuggestionController {

    private final ProductSuggestionService service;
    private final BrandPartnerRepository brandPartnerRepository;

    public record RequestDto(@NotBlank @Size(min = 3, max = 200) String query,
                             ProductCategory category,
                             Gender gender,
                             @Pattern(regexp = "de|en") String language) {}

    public record Suggestion(String name, String description) {}

    public record ResponseDto(List<Suggestion> suggestions) {}

    @PostMapping
    public ResponseDto suggest(@Valid @RequestBody RequestDto dto, @AuthenticationPrincipal User user) {
        ProductEditAccess.requireNotSuspended(brandPartnerRepository.requireByUser(user));
        return new ResponseDto(service.suggest(user, dto));
    }
}
