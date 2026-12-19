package com.enunas.backend.product.dto;

import com.enunas.backend.media.dto.ProductImageResponseDto;
import com.enunas.backend.media.dto.ProductVideoResponseDto;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.product.*;
import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Function;

@Getter
@Builder(toBuilder = true)
public class ProductResponseDto {

    private Long id;
    private String name;
    private String slug;
    /** What the customer pays: the cheapest currently-active listing's price, after any discount
     *  on that listing. Null when the product has no active listing. */
    private BigDecimal price;

    /**
     * The price {@link #price} was reduced from — the same listing's undiscounted price — for the
     * storefront to strike through. Null whenever the product is not on sale, so "on sale" is
     * exactly "originalPrice is present"; it is never equal to {@code price}.
     */
    private BigDecimal originalPrice;
    private Long brandId;
    private String brandName;
    private String description;
    private String inspirationStory;
    private ProductCategory category;
    private List<ProductCatalogueCategory> catalogueCategory;
    private ProductType productType;
    private OutfitSlot outfitSlot;
    private Gender gender;
    private String material;
    private String originCountry;
    private String careInstructions;
    private String collectionName;
    private LocalDate releaseDate;

    /**
     * "Coming Soon": the product's {@link #releaseDate} is still in the future, so it is shown on the
     * storefront but is not purchasable and carries no {@link #price}. Derived from {@code releaseDate}
     * at mapping time — {@code releaseDate} is the single switch, overriding the listing's own
     * availability window (see the checkout guard in {@code CheckoutPricing.resolveAndValidateListings}).
     */
    private boolean preview;
    private int returnPeriodDays;
    private ProductStatus status;
    private Long creatorId;
    private String creatorEmail;
    private Boolean completeTheLookEnabled;
    private List<CompleteTheLookCardDto> completeTheLookProducts;
    private List<ProductColorDto> colors;
    private List<ProductVariantResponseDto> variants;
    private List<ProductImageResponseDto> images;
    private List<ProductVideoResponseDto> videos;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private com.enunas.backend.sizechart.GarmentKind garmentKind;
    private com.enunas.backend.sizechart.Fit fit;
    /** The chart attached to this product, if any. */
    private Long sizeChartId;
    /** The chart that applies (attached or brand default). Detail responses only; null in lists. */
    private com.enunas.backend.sizechart.dto.SizeChartResponseDto sizeChart;

    /** Resolved GPSR block (product value else brand default). Detail responses only; null in lists. */
    private ProductSafetyDto productSafety;
    private Integer producerGuaranteeYears;

    /** Maps product to DTO without own/CTL prices (price = null). */
    public static ProductResponseDto from(Product product, MediaUrlResolver resolver) {
        return from(product, null, id -> null, resolver);
    }

    /** Back-compat overload: CTL prices only, own price = null. */
    public static ProductResponseDto from(Product product, Function<Long, DisplayPrice> ctlPriceProvider, MediaUrlResolver resolver) {
        return from(product, null, ctlPriceProvider, resolver);
    }

    /**
     * Maps product to DTO with the product's own lowest active listing {@code price} and
     * CTL card prices supplied by {@code ctlPriceProvider}. The provider receives the related
     * product's id and returns its lowest active price, or null when no active listing exists.
     */
    public static ProductResponseDto from(Product product, DisplayPrice price, Function<Long, DisplayPrice> ctlPriceProvider, MediaUrlResolver resolver) {
        boolean preview = product.getReleaseDate() != null
                && product.getReleaseDate().isAfter(LocalDate.now());
        return ProductResponseDto.builder()
                .id(product.getId())
                .name(product.getName())
                .slug(product.getSlug())
                .preview(preview)
                .price(preview || price == null ? null : price.current())
                .originalPrice(preview || price == null ? null : price.original())
                .brandId(product.getBrand() != null ? product.getBrand().getId() : null)
                .brandName(product.getBrand() != null ? product.getBrand().getBrandName() : null)
                .description(product.getDescription())
                .inspirationStory(product.getInspirationStory())
                .category(product.getCategory())
                .catalogueCategory(product.getCatalogueCategory())
                .productType(product.getProductType())
                .outfitSlot(product.getOutfitSlot())
                .gender(product.getGender())
                .material(product.getMaterial())
                .originCountry(product.getOriginCountry())
                .careInstructions(product.getCareInstructions())
                .collectionName(product.getCollectionName())
                .releaseDate(product.getReleaseDate())
                .returnPeriodDays(product.getReturnPeriodDays())
                .status(product.getStatus())
                .creatorId(product.getCreator().getId())
                .creatorEmail(product.getCreator().getEmail())
                .completeTheLookEnabled(product.getCompleteTheLookEnabled())
                .completeTheLookProducts(product.getCompleteTheLookProducts().stream()
                        .map(p -> CompleteTheLookCardDto.from(p, ctlPriceProvider.apply(p.getId()), resolver))
                        .toList())
                // Keep .colors(...) before .images(...): loading the colours first populates the
                // persistence context so ProductImageResponseDto.from's image.getProductColor()
                // resolves from it instead of firing a SELECT per image.
                .colors(product.getColors().stream().map(ProductColorDto::from).toList())
                .variants(product.getVariants().stream()
                        .map(ProductVariantResponseDto::from)
                        .toList())
                .images(product.getImages().stream()
                        .map(img -> ProductImageResponseDto.from(img, resolver))
                        .toList())
                .videos(product.getVideos().stream()
                        .map(video -> ProductVideoResponseDto.from(video, resolver))
                        .toList())
                .createdAt(product.getCreatedAt())
                .updatedAt(product.getUpdatedAt())
                .garmentKind(product.getGarmentKind())
                .fit(product.getFit())
                .producerGuaranteeYears(product.getProducerGuaranteeYears())
                .sizeChartId(product.getSizeChart() == null ? null : product.getSizeChart().getId())
                .build();
    }
}
