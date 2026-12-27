package com.enunas.backend.upsell;

import com.enunas.backend.common.MoneyMath;
import com.enunas.backend.exception.OrderNotFoundException;
import com.enunas.backend.exception.ProductNotFoundException;
import com.enunas.backend.order.Order;
import com.enunas.backend.order.OrderItem;
import com.enunas.backend.order.OrderRepository;
import com.enunas.backend.order.OrderStatus;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.product.ProductService;
import com.enunas.backend.product.dto.ProductResponseDto;
import com.enunas.backend.product.productlisting.ProductListing;
import com.enunas.backend.product.productlisting.ProductListingRepository;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.DoubleSupplier;

/**
 * Owns the post-purchase offer: eligibility roll, product choice, deadline, and how the discount
 * lands on a cart. The frontend only renders what this returns; checkout only reads the outcome.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UpsellOfferService {

    private final UpsellOfferRepository offerRepository;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final ProductListingRepository listingRepository;
    private final ProductService productService;
    private final UpsellProperties properties;
    private final UpsellSettings settings;
    private final DoubleSupplier upsellRandom;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;

    /**
     * What pricing gets back for a requested offer: either applied (the offer id and the gross
     * discount on the cart) or rejected (a German reason for the customer, nothing applied).
     */
    public record Outcome(Long offerId, BigDecimal discount, String rejection) {
        static Outcome rejected(String reason) {
            return new Outcome(null, null, reason);
        }

        public boolean applied() {
            return rejection == null;
        }
    }

    /**
     * Rolls once per paid order. The responses of both endpoints are built AFTER the offer's own
     * transaction ends: the product lookup throws when the product has left the storefront, and
     * inside a shared transaction that would mark it rollback-only and turn the answer into a 500.
     */
    public UpsellOfferResponseDto roll(String orderNumber, User buyer) {
        return transactionTemplate.execute(tx -> rollOnce(orderNumber, buyer))
                .map(this::respond)
                .orElseGet(() -> UpsellOfferResponseDto.builder()
                        .eligible(false).serverNow(now().toInstant(ZoneOffset.UTC)).build());
    }

    public UpsellOfferResponseDto get(String orderNumber, User buyer) {
        UpsellOffer offer = transactionTemplate.execute(tx -> offerRepository
                .findByOrderId(ownedOrder(orderNumber, buyer).getId())
                .orElseThrow(() -> new OrderNotFoundException("Für diese Bestellung gibt es kein Angebot.")));
        return respond(offer);
    }

    /** Empty when nothing is persisted yet: a later call may still find the order paid or the feature on. */
    private Optional<UpsellOffer> rollOnce(String orderNumber, User buyer) {
        // Row lock serializes concurrent first calls, so an order can only ever roll once.
        Order order = orderRepository.findByIdForUpdate(ownedOrder(orderNumber, buyer).getId()).orElseThrow();
        Optional<UpsellOffer> existing = offerRepository.findByOrderId(order.getId());
        if (existing.isPresent()) {
            return existing;
        }
        UpsellSettings.Values current = settings.get();
        if (!current.enabled() || order.getUpsellOfferId() != null || !isPaid(order)) {
            return Optional.empty();
        }

        LocalDateTime now = now();
        Optional<ProductListing> listing = upsellRandom.getAsDouble() * 100 < current.chancePercent()
                ? pickListing(buyer.getId())
                : Optional.empty();
        UpsellOffer offer = UpsellOffer.builder()
                .orderId(order.getId())
                .customerId(buyer.getId())
                .productId(listing.map(l -> l.getProduct().getId()).orElse(null))
                .listingId(listing.map(ProductListing::getId).orElse(null))
                .percent((short) properties.percent())
                .status(listing.isPresent() ? UpsellStatus.OFFERED : UpsellStatus.NOT_ELIGIBLE)
                .createdAt(now)
                .expiresAt(listing.isPresent() ? now.plusMinutes(properties.windowMinutes()) : null)
                .build();
        return Optional.of(offerRepository.save(offer));
    }

    /**
     * Applies the offer to ONE unit of the first cart line of the offered product (not itself on
     * sale), as a platform-funded line discount, so the brand is paid out on the full price (same
     * absorption as an ADMIN code). The items must already carry their pre-discount money snapshot.
     *
     * <p>Never throws for an unusable offer: it returns a rejection and leaves the cart untouched,
     * and the caller decides whether that fails the order or only annotates the preview.
     */
    public Outcome apply(Long offerId, User buyer, List<OrderItem> items) {
        UpsellOffer offer = offerRepository.findById(offerId)
                .filter(o -> o.getCustomerId().equals(buyer.getId()))
                .orElse(null);
        if (offer == null) {
            return Outcome.rejected("Dieses Angebot ist nicht gültig.");
        }
        String unusable = switch (offer.statusAt(now())) {
            case OFFERED -> null;
            case NOT_ELIGIBLE -> "Dieses Angebot ist nicht gültig.";
            case REDEEMED -> "Dieses Angebot wurde bereits eingelöst.";
            case EXPIRED -> "Dieses Angebot ist abgelaufen.";
        };
        if (unusable != null) {
            return Outcome.rejected(unusable);
        }
        OrderItem line = items.stream()
                .filter(i -> i.getVariant().getProduct().getId().equals(offer.getProductId())
                        && i.getDiscountPriceAtPurchase() == null)
                .findFirst().orElse(null);
        if (line == null) {
            return Outcome.rejected("Der Artikel aus dem Angebot ist nicht im Warenkorb.");
        }

        BigDecimal unitDiscount = offer.unitDiscount(line.getPriceAtPurchase());
        BigDecimal linePercent = unitDiscount.divide(line.getLineGross(), 10, RoundingMode.HALF_UP);
        BigDecimal platformShareNet = MoneyMath.round2(line.getLineNet().multiply(linePercent));
        if (platformShareNet.compareTo(line.getBaseCommissionNet()) > 0) {
            return Outcome.rejected("Dieses Angebot ist für diesen Artikel nicht verfügbar.");
        }
        line.applyMoneySnapshot(line.getCommissionRate(), Boolean.TRUE.equals(line.getBrandIsDomestic()),
                line.getVatRateProduct(), line.getVatRateService(), platformShareNet, BigDecimal.ZERO, linePercent);
        return new Outcome(offer.getId(), unitDiscount, null);
    }

    /** Called from the paid webhook, inside its transaction. A failed payment never gets here. */
    public void markRedeemed(Long offerId, Long orderId) {
        offerRepository.findById(offerId).ifPresent(offer -> {
            if (offer.getStatus() == UpsellStatus.REDEEMED) {
                log.warn("Upsell offer {} already redeemed by order {}; order {} was paid with it too",
                        offerId, offer.getRedeemedOrderId(), orderId);
                return;
            }
            offer.setStatus(UpsellStatus.REDEEMED);
            offer.setRedeemedOrderId(orderId);
        });
    }

    /**
     * The newest offerable product the buyer has never bought nor been offered; empty (no offer)
     * when every candidate is one they already own or were already shown. The place to plug in personalized ranking later.
     */
    private Optional<ProductListing> pickListing(Long buyerId) {
        Set<Long> excluded = new HashSet<>(
                offerRepository.findBoughtProductIds(buyerId, OrderStatus.PAID_ORDER_STATUSES));
        excluded.addAll(offerRepository.findOfferedProductIds(buyerId));
        return offerRepository.findOfferableListings(excluded, PageRequest.of(0, 1)).stream().findFirst();
    }

    private UpsellOfferResponseDto respond(UpsellOffer offer) {
        LocalDateTime now = now();
        var dto = UpsellOfferResponseDto.builder()
                .eligible(offer.isEligible())
                .offerId(offer.getId())
                .status(offer.statusAt(now))
                .percent((int) offer.getPercent())
                .serverNow(now.toInstant(ZoneOffset.UTC));
        if (!offer.isEligible()) {
            return dto.build();
        }
        dto.offeredAt(offer.getCreatedAt().toInstant(ZoneOffset.UTC))
                .expiresAt(offer.getExpiresAt().toInstant(ZoneOffset.UTC))
                .listingId(offer.getListingId());
        ProductResponseDto product = product(offer.getProductId());
        if (product == null) {
            return dto.build();
        }
        dto.product(product);
        // No price for a listing the checkout would refuse, even if the product has another one.
        listingRepository.findStorefrontVisibleById(offer.getListingId()).ifPresent(l -> {
            BigDecimal listPrice = l.getEffectiveGross();
            dto.listPrice(listPrice).offerPrice(listPrice.subtract(offer.unitDiscount(listPrice)));
        });
        return dto.build();
    }

    /** Null when the product has since left the storefront: then only the offer row still answers, no price. */
    private ProductResponseDto product(Long productId) {
        try {
            return productService.getProductById(productId, null);
        } catch (ProductNotFoundException e) {
            return null;
        }
    }

    private Order ownedOrder(String orderNumber, User buyer) {
        Order order = orderRepository.findByOrderNumber(orderNumber)
                .orElseThrow(() -> new OrderNotFoundException("Bestellung nicht gefunden: " + orderNumber));
        if (!order.getBuyer().getId().equals(buyer.getId())) {
            throw new SecurityException("Diese Bestellung gehört nicht zu deinem Konto.");
        }
        return order;
    }

    private boolean isPaid(Order order) {
        return OrderStatus.PAID_ORDER_STATUSES.contains(order.getStatus())
                && paymentRepository.findByOrderId(order.getId()).map(p -> p.getPaidAt() != null).orElse(false);
    }

    /** Microseconds: what Postgres stores, so a fresh response and a reload show the same expiresAt. */
    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
