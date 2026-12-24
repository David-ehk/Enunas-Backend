package com.enunas.backend.product;

import com.enunas.backend.user.Role;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Who may see one product, its listings, stock and media: everyone while it is storefront-visible,
 * otherwise only its own brand and admins. The gate keeps unbuyable products off the storefront; it
 * does not hide a brand's own catalogue from it. {@code viewer} is null for anonymous traffic
 * (GET /products/** is permitAll).
 */
@Component
@RequiredArgsConstructor
public class ProductVisibility {

    private final ProductRepository productRepository;

    public boolean isVisibleTo(Long productId, User viewer) {
        return !productRepository.findStorefrontVisibleIds(Set.of(productId)).isEmpty()
                || (viewer != null && productRepository.findById(productId)
                        .filter(product -> isManagedBy(product, viewer)).isPresent());
    }

    /** The product's own brand, or an admin. */
    public static boolean isManagedBy(Product product, User viewer) {
        if (viewer == null) return false;
        return viewer.getRole() == Role.ADMIN
                || (product.getCreator() != null && product.getCreator().getId().equals(viewer.getId()));
    }
}
