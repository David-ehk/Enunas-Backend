package com.enunas.backend.upsell;

import com.enunas.backend.order.OrderStatus;
import com.enunas.backend.product.productlisting.ProductListing;
import com.enunas.backend.product.productlisting.ProductListingRepository;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface UpsellOfferRepository extends JpaRepository<UpsellOffer, Long> {

    Optional<UpsellOffer> findByOrderId(Long orderId);

    /**
     * Every product the buyer has ever bought, the triggering order included. "Bought" is a paid
     * status OR a recorded payment, so an order cancelled after payment (admin cancel, late-payment
     * refund) still counts: a customer is never offered something they already paid for.
     */
    @Query("SELECT DISTINCT oi.variant.product.id FROM OrderItem oi "
           + "WHERE oi.order.buyer.id = :buyerId AND (oi.order.status IN :paidStatuses "
           + "OR EXISTS (SELECT p.id FROM Payment p WHERE p.order = oi.order AND p.paidAt IS NOT NULL))")
    List<Long> findBoughtProductIds(@Param("buyerId") Long buyerId,
                                    @Param("paidStatuses") Collection<OrderStatus> paidStatuses);

    /** Every product ever offered to the buyer, whatever happened to the offer: never offer one twice. */
    @Query("SELECT DISTINCT o.productId FROM UpsellOffer o WHERE o.customerId = :buyerId AND o.productId IS NOT NULL")
    List<Long> findOfferedProductIds(@Param("buyerId") Long buyerId);

    /**
     * Storefront-visible (so released, ACTIVE, in its window), not on sale, in stock, not excluded;
     * newest product first, then lowest listing id — deterministic.
     */
    @Query("SELECT l FROM ProductListing l WHERE " + ProductListingRepository.STOREFRONT_VISIBLE
           + " AND l.discountPrice IS NULL AND l.variant.stockQuantity > 0"
           + " AND l.product.id NOT IN :excluded"
           + " ORDER BY l.product.createdAt DESC, l.product.id DESC, l.id ASC")
    List<ProductListing> findOfferableListings(@Param("excluded") Collection<Long> excluded, Pageable pageable);
}
