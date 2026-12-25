package com.enunas.backend.product;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.BrandStatus;
import com.enunas.backend.exception.ProductNotFoundException;
import com.enunas.backend.user.User;

import java.util.Optional;

/**
 * Who may change what a brand sells: only the brand that owns it, and only while it is not suspended.
 * Orders, returns, withdrawals and the brand's own profile are not part of this; a suspended brand
 * still has to finish those.
 */
public final class ProductEditAccess {

    private ProductEditAccess() {}

    public static Product requireEditable(ProductRepository products, Long productId, User user) {
        return requireEditable(products.findById(productId), productId, user);
    }

    /**
     * For a caller that saves the product: a save writes every column, status included, so without the
     * lock it would undo the admin's hide or reject running beside it. Must be the request's first load
     * of the product, otherwise the session hands back the old values.
     */
    public static Product requireEditableForUpdate(ProductRepository products, Long productId, User user) {
        return requireEditable(products.findByIdWithLock(productId), productId, user);
    }

    private static Product requireEditable(Optional<Product> found, Long productId, User user) {
        Product product = found
                .orElseThrow(() -> new ProductNotFoundException("Product not found with id: " + productId));
        requireEditable(product, user);
        return product;
    }

    /** Ownership first, so nobody learns the state of a foreign brand. */
    public static void requireEditable(Product product, User user) {
        if (!product.getCreator().getId().equals(user.getId())) {
            throw new SecurityException("You do not own this product");
        }
        requireNotSuspended(product.getBrand());
    }

    /** A stored product always has a brand; the null check only covers entities that are not from the database. */
    public static void requireNotSuspended(BrandPartner brand) {
        if (brand != null && brand.getStatus() == BrandStatus.SUSPENDED) {
            throw new IllegalStateException(
                    "Deine Marke ist gesperrt. Produkte und Rabattcodes kannst du gerade nicht ändern.");
        }
    }
}
