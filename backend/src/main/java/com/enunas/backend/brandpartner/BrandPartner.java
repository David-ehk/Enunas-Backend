package com.enunas.backend.brandpartner;

import com.enunas.backend.common.EuCountries;
import com.enunas.backend.product.EconomicOperators;
import com.enunas.backend.product.Product;
import com.enunas.backend.user.User;
import jakarta.persistence.*;
import org.hibernate.annotations.DynamicUpdate;
import lombok.*;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Entity
// Writes only changed columns: a profile save beside the admin's suspension must not write the old status back.
@DynamicUpdate
@Table(name = "brand_partners")
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class BrandPartner {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;

    @Column(nullable = false, unique = true)
    private String brandName;

    /** URL-safe identifier derived from brandName, used for routing (e.g. /brand/{slug}). */
    @Column(nullable = false, unique = true)
    private String slug;

    /**
     * Contact person behind the brand. Nullable in DB (brands onboarded before V12 have none);
     * required at onboarding via @NotBlank in RegisterBrandPartnerDto.
     */
    private String firstName;

    private String lastName;

    @Column(columnDefinition = "TEXT")
    private String description;

    private String logoStorageKey;

    /** Net-new, key-only from birth — no legacy free-text hero_image_url ever existed. */
    private String heroStorageKey;

    private String websiteUrl;

    private String instagramHandle;

    private String tiktokHandle;

    /** Onboarding metadata — typically an ISO 3166-1 alpha-2 country code. */
    private String country;

    /**
     * Whether the brand is a domestic (German) VAT-registered business. Drives VAT treatment of
     * the platform commission: domestic ⇒ commission carries 19% VAT; foreign ⇒ reverse charge
     * (commissionVat = 0). Set explicitly during onboarding — never inferred from {@link #country}.
     */
    @Column(nullable = false)
    @Builder.Default
    private boolean domestic = true;

    /** USt-IdNr (VAT identification number). Nullable; feeds the future commission Gutschrift. */
    private String vatId;

    /** Steuernummer (German tax number). Nullable; optional alongside {@link #vatId}. */
    private String taxNumber;

    // ===== Seller identity (PStTG). Nullable; enforced only when app.tax.seller-identity-required. =====

    @Enumerated(EnumType.STRING)
    private SellerType sellerType;

    /** Individuals only. */
    private java.time.LocalDate dateOfBirth;

    /** Steuer-IdNr (individuals) / Steuernummer-equivalent for the reporting platform. */
    private String taxIdentificationNumber;

    /** Handelsregisternummer or equivalent (entities only). */
    private String businessRegistrationNumber;

    /** When the BZSt eVatR confirmation last ran for {@link #vatId}; null = never / since changed. */
    private Instant vatIdVerifiedAt;

    /** Raw eVatR answer kept as proof of the qualified confirmation. */
    @Column(columnDefinition = "TEXT")
    private String vatIdVerificationResult;

    // ===== §22f UStG: supplier legal name + postal address (Pflichtangabe 1; also serves as the
    // shipment-origin / Versandursprung, Pflichtangabe 4, assuming the brand ships from its business
    // address). Nullable in DB; required at onboarding via the DTO. =====
    // This is TAX master data. Where customers send RETURNS is the separate return* block below.

    private String legalName;

    private String addressStreet;

    private String addressPostalCode;

    private String addressCity;

    /** ISO 3166-1 alpha-2 country code of the business address. */
    private String addressCountry;

    // ===== Returns destination — where customers physically ship goods back to. =====
    // Deliberately separate from the §22f block above: that address identifies the supplier for
    // tax purposes, this one routes parcels. A brand fulfilling through a 3PL or a dedicated
    // returns warehouse sets these; everything is nullable and a brand that sets nothing falls
    // back to its §22f address (see BrandReturnAddress.of — the single fallback rule).
    //
    // NEVER feed these into `domestic`. That flag is derived from addressCountry alone
    // (BrandPartnerService.applyMasterData) and a warehouse abroad must not flip VAT treatment.

    private String returnRecipient;

    private String returnStreet;

    private String returnPostalCode;

    private String returnCity;

    /** ISO 3166-1 alpha-2 country code of the returns destination. */
    private String returnCountry;

    /** Free-text handling notes shown to the customer alongside the address (e.g. gate code). */
    @Column(columnDefinition = "TEXT")
    private String returnInstructions;

    /** Public business contact email; distinct from the User login email. */
    private String contactEmail;

    // GPSR defaults, overridden per product. Blank = not set.
    @Embedded
    @Builder.Default
    private EconomicOperators operators = new EconomicOperators();

    private Instant safetyReminderSentAt;

    /** Whether the brand wants an email for each new paid order with its items (self-serve toggle). */
    @Column(nullable = false)
    @Builder.Default
    private boolean notifyNewOrders = true;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    @Setter(AccessLevel.NONE)
    private BrandStatus status = BrandStatus.PENDING_REVIEW;

    // Kept in sync with status — use setStatus() rather than setting this directly
    @Builder.Default
    @Setter(AccessLevel.NONE)
    private boolean approved = false;

    public void setStatus(BrandStatus status) {
        this.status = status;
        this.approved = (status == BrandStatus.ACTIVE);
    }

    @OneToMany(mappedBy = "brand", fetch = FetchType.LAZY,
               cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private List<Product> products = new ArrayList<>();

    @Column(updatable = false)
    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }

    public List<Product> getProducts() {
        return products == null ? List.of() : Collections.unmodifiableList(products);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof BrandPartner other)) return false;
        return id != null && id.equals(other.id);
    }

    /** Where brand-facing notices go: the contact email, else the owner's login email. */
    public String notificationEmail() {
        return contactEmail != null ? contactEmail : (user != null ? user.getEmail() : null);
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

    /** Country that decides EU establishment: business address, else the legacy onboarding country. */
    public String establishmentCountry() {
        return addressCountry != null && !addressCountry.isBlank() ? addressCountry : country;
    }

    public boolean isEuEstablished() {
        return EuCountries.isEu(establishmentCountry());
    }

    /** GPSR fields a product without its own data would still lack; empty = the brand can create products. */
    public List<String> missingSafetyDefaults() {
        return getOperators().normalized().missingFields(isEuEstablished());
    }

    /**
     * Required seller-identity fields (PStTG) that are still blank, in report order. Shared by the
     * onboarding gate and the PStTG report so they cannot disagree: either tax id satisfies the
     * tax-id requirement; dateOfBirth only for INDIVIDUAL, businessRegistrationNumber only for ENTITY.
     */
    public List<String> missingSellerIdentity() {
        List<String> missing = new ArrayList<>();
        if (sellerType == null) missing.add("sellerType");
        if (!StringUtils.hasText(legalName)) missing.add("legalName");
        if (!StringUtils.hasText(addressStreet)) missing.add("addressStreet");
        if (!StringUtils.hasText(addressPostalCode)) missing.add("addressPostalCode");
        if (!StringUtils.hasText(addressCity)) missing.add("addressCity");
        if (!StringUtils.hasText(addressCountry)) missing.add("addressCountry");
        if (!StringUtils.hasText(taxIdentificationNumber) && !StringUtils.hasText(taxNumber)) {
            missing.add("taxIdentificationNumber");
        }
        if (sellerType == SellerType.INDIVIDUAL && dateOfBirth == null) missing.add("dateOfBirth");
        if (sellerType == SellerType.ENTITY && !StringUtils.hasText(businessRegistrationNumber)) {
            missing.add("businessRegistrationNumber");
        }
        return missing;
    }
}
