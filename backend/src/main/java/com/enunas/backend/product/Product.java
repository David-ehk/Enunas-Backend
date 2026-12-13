package com.enunas.backend.product;

import com.enunas.backend.common.EuCountries;
import com.enunas.backend.sizechart.Fit;
import com.enunas.backend.sizechart.GarmentKind;
import com.enunas.backend.sizechart.SizeChart;
import com.enunas.backend.media.ProductImage;
import com.enunas.backend.media.ProductVideo;
import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.product.productanalytics.ProductAnalytics;
import com.enunas.backend.product.producteconomics.ProductEconomics;
import com.enunas.backend.product.productvariant.ProductColor;
import com.enunas.backend.product.productvariant.ProductVariant;
import com.enunas.backend.user.User;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

@Entity
@Table(name = "products")
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class Product {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    /** Stable, unique URL slug. Populated by ProductService on create/update. */
    @Column(nullable = false, unique = true)
    private String slug;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "brand_id", nullable = false)
    private BrandPartner brand;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(columnDefinition = "TEXT")
    private String inspirationStory;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private ProductCategory category = ProductCategory.CLOTHING;

    @ElementCollection
    @CollectionTable(name = "product_catalogue_categories", joinColumns = @JoinColumn(name = "product_id"))
    @Column(name = "category")
    @Enumerated(EnumType.STRING)
    @Builder.Default
    private List<ProductCatalogueCategory> catalogueCategory = new ArrayList<>();

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private Gender gender = Gender.UNISEX;

    @Enumerated(EnumType.STRING)
    @Column(name = "product_type", nullable = false)
    @Builder.Default
    private ProductType productType = ProductType.T_SHIRT;

    /** Derived from productType — always recomputed on persist/update. Never set manually. */
    @Enumerated(EnumType.STRING)
    @Column(name = "outfit_slot", nullable = false)
    private OutfitSlot outfitSlot;

    private String material;

    private String originCountry;

    @Column(columnDefinition = "TEXT")
    private String careInstructions;

    private String collectionName;

    private LocalDate releaseDate;

    /** Explicitly attached chart; null means the brand default applies (SizeChartService.resolveFor). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "size_chart_id")
    private SizeChart sizeChart;

    @Enumerated(EnumType.STRING)
    @Column(name = "garment_kind")
    private GarmentKind garmentKind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private Fit fit = Fit.REGULAR;

    // GPSR overrides; blank falls back to the brand (see resolvedOperators).
    @Embedded
    @Builder.Default
    private EconomicOperators operators = new EconomicOperators();

    @Column(columnDefinition = "TEXT")
    private String safetyInformation;

    private Integer producerGuaranteeYears;

    @Builder.Default
    private int returnPeriodDays = 14;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private ProductStatus status = ProductStatus.ACTIVE;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "creator_id", nullable = false)
    private User creator;

    @OneToOne(mappedBy = "product", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private ProductEconomics economics;

    @OneToOne(mappedBy = "product", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private ProductAnalytics analytics;

    @OneToMany(mappedBy = "product", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private List<ProductVariant> variants = new ArrayList<>();

    @OneToMany(mappedBy = "product", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private List<ProductImage> images = new ArrayList<>();

    @OneToMany(mappedBy = "product")
    @Builder.Default
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private List<ProductColor> colors = new ArrayList<>();

    @OneToMany(mappedBy = "product", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private List<ProductVideo> videos = new ArrayList<>();

    @ManyToMany
    @JoinTable(
        name = "product_complete_the_look",
        joinColumns = @JoinColumn(name = "product_id"),
        inverseJoinColumns = @JoinColumn(name = "related_product_id")
    )
    @Builder.Default
    private Set<Product> completeTheLookProducts = new HashSet<>();

    @Column(nullable = false)
    @Builder.Default
    private Boolean completeTheLookEnabled = false;

    // ===== Moderation metadata =====

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "moderated_by")
    private User moderatedBy;

    private LocalDateTime moderatedAt;

    @Column(columnDefinition = "TEXT")
    private String rejectionReason;

    @Column(updatable = false)
    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
        outfitSlot = computeOutfitSlot();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
        outfitSlot = computeOutfitSlot();
    }

    private OutfitSlot computeOutfitSlot() {
        if (productType == null) return OutfitSlot.TOP;
        return switch (productType) {
            // DRESS occupies the torso slot; OTHER is the catch-all, bucketed as an accessory
            case T_SHIRT, LONGSLEEVE, SHIRT, HOODIE, ZIP_HOODIE, SWEATER, DRESS -> OutfitSlot.TOP;
            case JEANS, CARGO_PANTS, JOGGER, SHORTS, PANTS, SKIRT               -> OutfitSlot.BOTTOM;
            case JACKET, COAT                                                    -> OutfitSlot.OUTERWEAR;
            case SNEAKERS, BOOTS                                                 -> OutfitSlot.FOOTWEAR;
            case CAP, BEANIE, BAG, BELT, JEWELRY, OTHER                          -> OutfitSlot.ACCESSORY;
        };
    }

    // ===== Collection access =====

    public List<ProductVariant> getVariants() {
        return variants == null ? List.of() : Collections.unmodifiableList(variants);
    }

    public List<ProductImage> getImages() {
        return images == null ? List.of() : Collections.unmodifiableList(images);
    }

    public List<ProductColor> getColors() {
        return colors == null ? List.of() : Collections.unmodifiableList(colors);
    }

    public List<ProductVideo> getVideos() {
        return videos == null ? List.of() : Collections.unmodifiableList(videos);
    }

    public void addVariant(ProductVariant variant) {
        if (variants == null) variants = new ArrayList<>();
        variants.add(variant);
        variant.setProduct(this);
    }

    public void addImage(ProductImage image) {
        if (images == null) images = new ArrayList<>();
        images.add(image);
        image.setProduct(this);
    }

    public void addVideo(ProductVideo video) {
        if (videos == null) videos = new ArrayList<>();
        videos.add(video);
        video.setProduct(this);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Product other)) return false;
        return id != null && id.equals(other.id);
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    /** Hibernate loads an all-null embedded as null; never hand that out. */
    public EconomicOperators getOperators() {
        if (operators == null) operators = new EconomicOperators();
        return operators;
    }

    /** Product values over brand defaults. */
    public EconomicOperators resolvedOperators() {
        return getOperators().resolveOver(brand.getOperators());
    }

    /** GPSR fields still missing after the brand fallback; empty = complete (approval gate). */
    public List<String> missingSafetyFields() {
        return resolvedOperators().missingFields(EuCountries.isEu(brand.establishmentCountry()));
    }

    /** GPSR Art. 19: no offer without manufacturer data. */
    public void requireCompleteSafety() {
        rejectIfMissing(missingSafetyFields());
    }

    /**
     * Call before mutating the product or its brand, run the result afterwards: rejects a change that
     * makes the product ACTIVE while incomplete, or takes a field away from an ACTIVE one. Edits of an
     * already incomplete product that take nothing away pass.
     */
    public Runnable safetyGuard() {
        List<String> before = status == ProductStatus.ACTIVE ? missingSafetyFields() : List.of();
        return () -> {
            if (status != ProductStatus.ACTIVE) return;
            List<String> after = missingSafetyFields();
            if (!before.containsAll(after)) rejectIfMissing(after);
        };
    }

    private static void rejectIfMissing(List<String> missing) {
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "Produktsicherheitsangaben unvollständig: " + String.join(", ", missing));
        }
    }
}
