package com.enunas.backend.order;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.brandeconomics.BrandEconomics;
import com.enunas.backend.brandpartner.brandeconomics.BrandEconomicsRepository;
import com.enunas.backend.customer.UserAddress;
import com.enunas.backend.customer.UserAddressRepository;
import com.enunas.backend.exception.AddressNotFoundException;
import com.enunas.backend.order.dto.CreateOrderDto;
import com.enunas.backend.order.dto.OrderItemRequestDto;
import com.enunas.backend.order.dto.ShippingAddressDto;
import com.enunas.backend.order.validation.AllowedShippingCountries;
import com.enunas.backend.media.ProductImage;
import com.enunas.backend.product.Product;
import com.enunas.backend.product.productlisting.ProductListing;
import com.enunas.backend.product.productlisting.ProductListingRepository;
import com.enunas.backend.product.productvariant.ProductVariant;
import com.enunas.backend.discount.DiscountApplication;
import com.enunas.backend.discount.DiscountService;
import com.enunas.backend.upsell.UpsellOfferException;
import com.enunas.backend.upsell.UpsellOfferService;
import com.enunas.backend.shipping.ShippingCostResult;
import com.enunas.backend.shipping.ShippingCostService;
import com.enunas.backend.user.User;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Prices a cart. Opens no transaction of its own: it runs inside its caller's, which the lazy
 * loading here relies on.
 */
@Component
@RequiredArgsConstructor
class CheckoutPricing {

    private final ProductListingRepository productListingRepository;
    private final BrandEconomicsRepository brandEconomicsRepository;
    private final DiscountService discountService;
    private final UserAddressRepository userAddressRepository;
    private final Validator validator;
    private final ShippingCostService shippingCostService;
    private final UpsellOfferService upsellOfferService;

    @Value("${enunas.platform.commission-rate:0.18}")
    private BigDecimal globalCommissionRate;

    @Value("${enunas.vat.product-rate:0.19}")
    private BigDecimal vatRateProduct;

    @Value("${enunas.vat.service-rate:0.19}")
    private BigDecimal vatRateService;

    /**
     * Prices a cart end to end — listing resolution, stock check, per-item money snapshot,
     * optional discount application, and per-brand shipping — without persisting anything. Shared
     * by {@link CheckoutService#createOrder} and {@link CheckoutService#previewOrder} so the checkout preview and the actual
     * Mollie charge can never drift.
     *
     * @param applyDiscount controls ONLY whether the code's usage is reserved, not whether the
     *                       discount is computed. Both paths compute the identical discount split,
     *                       so the preview quotes exactly what checkout will charge. When
     *                       {@code true} (real order creation) the code goes through
     *                       {@link com.enunas.backend.discount.DiscountService#validateAndApply},
     *                       which reserves one usage atomically. When {@code false} (checkout
     *                       preview) it goes through the side-effect-free
     *                       {@link com.enunas.backend.discount.DiscountService#validateAndCompute},
     *                       so a repeatable, non-committal preview never burns a usage.
     */
    OrderPricingDraft buildPricingDraft(CreateOrderDto dto, User buyer, boolean applyDiscount) {
        List<ProductListing> listings = resolveAndValidateListings(dto.getItems());

        for (int i = 0; i < dto.getItems().size(); i++) {
            OrderItemRequestDto itemDto = dto.getItems().get(i);
            ProductVariant variant = listings.get(i).getVariant();
            if (!variant.hasStock(itemDto.getQuantity())) {
                throw new IllegalStateException(
                        "Insufficient stock for: " + listings.get(i).getProduct().getName() +
                        " (" + variant.getColor() + " / " + variant.getSize() + ")" +
                        " — requested: " + itemDto.getQuantity() +
                        ", available: " + variant.getStockQuantity());
            }
        }

        List<OrderItem> orderItems = new ArrayList<>();
        BigDecimal subtotal = BigDecimal.ZERO;
        // brandId -> brand, and brandId -> that brand's OrderItems, in first-seen order — both
        // needed to make one ShippingCostService call per brand after this loop.
        Map<Long, BrandPartner> brandsById = new LinkedHashMap<>();
        Map<Long, List<OrderItem>> itemsByBrand = new LinkedHashMap<>();

        for (int i = 0; i < dto.getItems().size(); i++) {
            OrderItemRequestDto itemDto = dto.getItems().get(i);
            ProductListing pl = listings.get(i);
            ProductVariant variant = pl.getVariant();

            // lineGross is the customer-facing gross (sale gross if on sale, else regular gross).
            BigDecimal effectiveGross = pl.getEffectiveGross();
            BigDecimal lineGross = effectiveGross.multiply(BigDecimal.valueOf(itemDto.getQuantity()));
            subtotal = subtotal.add(lineGross);

            BrandPartner brand = pl.getProduct().getBrand();
            boolean domestic = (brand == null) || brand.isDomestic();
            BigDecimal rate = brand != null ? getBrandCommissionRate(brand.getId()) : BigDecimal.ZERO;

            OrderItem item = OrderItem.builder()
                    .variant(variant)
                    .listingIdSnapshot(pl.getId())
                    .productSnapshotName(pl.getProduct().getName())
                    .brandSnapshotName(brand != null ? brand.getBrandName() : null)
                    .variantSnapshotSku(variant.getSku())
                    .variantSnapshotColor(variant.getColor())
                    .variantSnapshotSize(variant.getSize())
                    .variantSnapshotImageKey(resolveThumbnailKey(pl.getProduct(), variant))
                    .priceAtPurchase(pl.getPrice())
                    .discountPriceAtPurchase(pl.getDiscountPrice())
                    .quantity(itemDto.getQuantity())
                    .lineGross(lineGross)
                    .lineTotal(lineGross)
                    .build();
            // Pre-discount pass: freezes lineNet/baseCommissionNet so the discount guard can read them.
            item.applyMoneySnapshot(rate, domestic, vatRateProduct, vatRateService);
            orderItems.add(item);

            if (brand != null) {
                brandsById.putIfAbsent(brand.getId(), brand);
                itemsByBrand.computeIfAbsent(brand.getId(), k -> new ArrayList<>()).add(item);
            }
        }

        // Upsell offer: the service folds its platform-funded one-unit discount into the line. An
        // offer that no longer applies fails order creation (422) but only annotates the preview,
        // so the checkout can tell the customer instead of silently quoting full price.
        UpsellOfferService.Outcome upsell = null;
        if (dto.getUpsellOfferId() != null) {
            if (dto.getDiscountCode() != null && !dto.getDiscountCode().isBlank()) {
                throw new UpsellOfferException("Upsell-Angebot kann nicht mit einem Rabattcode kombiniert werden.");
            }
            upsell = upsellOfferService.apply(dto.getUpsellOfferId(), buyer, orderItems);
            if (applyDiscount && !upsell.applied()) {
                throw new UpsellOfferException(upsell.rejection());
            }
        }

        // Apply optional discount code (max one per order — no stacking). Re-runs the money
        // snapshot per item with the NET discount shares folded in, so the ledger (which reads
        // commissionNet/commissionVat/brandPayout) stays correct per brand. The discount is ALWAYS
        // computed so preview and checkout quote the same total; only the usage reservation is
        // gated on applyDiscount — see this method's javadoc.
        DiscountApplication discount = null;
        if (dto.getDiscountCode() != null && !dto.getDiscountCode().isBlank()) {
            discount = applyDiscount
                    ? discountService.validateAndApply(dto.getDiscountCode(), orderItems)
                    : discountService.validateAndCompute(dto.getDiscountCode(), orderItems);
            for (int i = 0; i < orderItems.size(); i++) {
                OrderItem item = orderItems.get(i);
                DiscountApplication.ItemShare share = discount.itemShares().get(i);
                BigDecimal itemPercent = share.total().signum() > 0 ? discount.percent() : BigDecimal.ZERO;
                item.applyMoneySnapshot(item.getCommissionRate(), Boolean.TRUE.equals(item.getBrandIsDomestic()),
                        vatRateProduct, vatRateService,
                        share.platformShareNet(), share.brandShareNet(), itemPercent);
            }
        }

        // Customer-facing reduction is GROSS (= Σ lineGross − Σ customerGrossAfterDiscount); the
        // platform/brand discount aggregates on the Order are the NET absorption shares.
        BigDecimal customerSubtotalAfterDiscount = orderItems.stream()
                .map(OrderItem::getCustomerGrossAfterDiscount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal discountAmount = subtotal.subtract(customerSubtotalAfterDiscount);

        ShippingAddressDto resolvedAddress = resolveShippingAddress(dto, buyer);
        ShippingAddress destination = ShippingAddress.builder()
                .firstName(resolvedAddress.getFirstName())
                .lastName(resolvedAddress.getLastName())
                .street(resolvedAddress.getStreet())
                .houseNumber(resolvedAddress.getHouseNumber())
                .addressLine2(resolvedAddress.getAddressLine2())
                .city(resolvedAddress.getCity())
                .postalCode(resolvedAddress.getPostalCode())
                .country(resolvedAddress.getCountry())
                .phone(resolvedAddress.getPhone())
                .build();

        // 5. Shipping — one ShippingCostService call per distinct brand on the cart.
        List<OrderPricingDraft.ShippingLine> shippingLines = new ArrayList<>();
        BigDecimal shippingTotal = BigDecimal.ZERO;
        for (Map.Entry<Long, BrandPartner> e : brandsById.entrySet()) {
            BrandPartner brand = e.getValue();
            List<OrderItem> brandItems = itemsByBrand.get(e.getKey());
            ShippingCostResult result = shippingCostService.calculate(brand, destination, brandItems);
            shippingLines.add(new OrderPricingDraft.ShippingLine(brand.getId(), brand.getBrandName(), result));
            shippingTotal = shippingTotal.add(result.amount());
        }

        // 6. total = subtotal − discountAmount + shippingTotal — this is what Mollie charges and
        //    the webhook trusts (see Order.total's own javadoc, which already documented this
        //    formula before shipping was wired up to stop being hardcoded zero).
        BigDecimal total = subtotal.subtract(discountAmount).add(shippingTotal);

        return new OrderPricingDraft(orderItems, subtotal, discount, discountAmount,
                shippingLines, shippingTotal, total, resolvedAddress,
                listings.get(0).getCurrency(), upsell);
    }

    /**
     * The line's purchase-time thumbnail key, mirroring what the storefront shows for the ordered
     * colourway: the colour's own cover, else the product's shared cover, else null. "Cover" within
     * a group = primary, then lowest displayOrder, then lowest id.
     *
     * <p>Deliberately NOT three-tiered to "any image regardless of colour": showing a customer a
     * different colourway's photo (a red line item with a blue product shot) reads as a picking
     * error, which is worse than a placeholder. No image is preferable to the wrong image —
     * product owner's call. See spec 2026-09-10-order-item-image-snapshot-design.md §3.
     */
    private String resolveThumbnailKey(Product product, ProductVariant variant) {
        List<ProductImage> images = product.getImages();
        if (images.isEmpty()) {
            return null;
        }
        Long colourId = variant.getProductColor() != null ? variant.getProductColor().getId() : null;

        return pickCover(images, img ->
                        colourId != null && img.getProductColor() != null
                                && img.getProductColor().getId().equals(colourId))
                .or(() -> pickCover(images, img -> img.getProductColor() == null))
                .map(ProductImage::getStorageKey)
                .orElse(null);
    }

    private Optional<ProductImage> pickCover(List<ProductImage> images, Predicate<ProductImage> inGroup) {
        return images.stream()
                .filter(inGroup)
                .min(Comparator.comparing((ProductImage i) -> !i.isPrimary())
                        .thenComparingInt(ProductImage::getDisplayOrder)
                        .thenComparing(ProductImage::getId));
    }

    private List<ProductListing> resolveAndValidateListings(List<OrderItemRequestDto> items) {
        List<ProductListing> listings = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();

        for (OrderItemRequestDto item : items) {
            ProductListing pl = productListingRepository.findById(item.getListingId())
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Listing not found with id: " + item.getListingId()));

            if (!pl.isActive()) {
                throw new IllegalStateException("Listing " + pl.getId() + " is not active");
            }
            if (pl.getAvailableFrom() != null && now.isBefore(pl.getAvailableFrom())) {
                throw new IllegalStateException(
                        "Listing " + pl.getId() + " is not yet available (drop: " + pl.getAvailableFrom() + ")");
            }
            if (pl.getAvailableUntil() != null && now.isAfter(pl.getAvailableUntil())) {
                throw new IllegalStateException("Listing " + pl.getId() + " is no longer available");
            }
            // releaseDate is the storefront's master switch: a product with a future releaseDate is a
            // "Coming Soon" preview and is never purchasable, whatever the listing window says. The
            // browse/PDP side flags it preview=true with a null price; this is the matching buy-time
            // block (see ProductVisibility, ProductListingRepository.CURRENTLY_SELLABLE).
            LocalDate releaseDate = pl.getProduct().getReleaseDate();
            if (releaseDate != null && releaseDate.isAfter(LocalDate.now())) {
                throw new IllegalStateException("Product " + pl.getProduct().getId()
                        + " is not yet released (releases " + releaseDate + ")");
            }
            // Last on purpose: an item that is only not on sale yet must not be called gone.
            // Everything is added up, charged and booked in euros, so an old listing in another currency is refused.
            if (!"EUR".equals(pl.getCurrency()) || !productListingRepository.existsAdmittedById(pl.getId())) {
                throw new IllegalStateException("Listing " + pl.getId() + " is no longer available");
            }

            listings.add(pl);
        }
        return listings;
    }

    private BigDecimal getBrandCommissionRate(Long brandId) {
        return brandEconomicsRepository.findByBrandPartner_Id(brandId)
                .map(BrandEconomics::getDefaultCommissionRate)
                .filter(r -> r != null && r.compareTo(BigDecimal.ZERO) > 0)
                .orElse(globalCommissionRate);
    }

    /**
     * Resolves whichever address source the caller supplied (exactly one, enforced by
     * {@code @ExactlyOneAddressSource} at the DTO level) into a common {@link ShippingAddressDto}
     * shape. A saved address is loaded with an ownership check — a customer can never use another
     * customer's saved address — and re-checked against {@link AllowedShippingCountries}, since a
     * saved address's country was never restricted at save time (see {@code UserAddress} javadoc).
     * Both paths then run through the same {@link Validator} pass against {@link ShippingAddressDto}'s
     * own constraints — {@code UserAddressDto.postalCode} is intentionally looser (no German-format
     * pattern, since a saved address can be for any country at save time), so a saved address must be
     * re-validated here rather than trusted as-is; this keeps "validated identically regardless of
     * source" a structural guarantee instead of something achieved by two different manual checks.
     */
    private ShippingAddressDto resolveShippingAddress(CreateOrderDto dto, User buyer) {
        ShippingAddressDto resolved;
        if (dto.getSavedAddressId() != null) {
            UserAddress saved = userAddressRepository.findByIdAndUser(dto.getSavedAddressId(), buyer)
                    .orElseThrow(() -> new AddressNotFoundException(
                            "Saved address not found: " + dto.getSavedAddressId()));
            if (!AllowedShippingCountries.isAllowed(saved.getCountry())) {
                throw new IllegalArgumentException(
                        "Shipping to " + saved.getCountry() + " is not currently available");
            }
            resolved = ShippingAddressDto.from(saved);
        } else {
            resolved = dto.getShippingAddress();
        }
        var violations = validator.validate(resolved);
        if (!violations.isEmpty()) {
            var first = violations.iterator().next();
            throw new IllegalArgumentException(first.getPropertyPath() + ": " + first.getMessage());
        }
        return resolved;
    }
}
