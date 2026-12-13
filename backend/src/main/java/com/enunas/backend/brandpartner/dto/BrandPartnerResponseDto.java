package com.enunas.backend.brandpartner.dto;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.BrandReturnAddress;
import com.enunas.backend.brandpartner.BrandStatus;
import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfile;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.product.EconomicOperators;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import lombok.Builder;
import lombok.Getter;

import java.time.LocalDateTime;
import java.util.List;

@Getter
@Builder
public class BrandPartnerResponseDto {

    private Long id;
    private String brandName;
    private String slug;
    /** Contact person behind the brand — null for brands onboarded before V12. */
    private String firstName;
    private String lastName;
    private String description;
    private String logoUrl;
    /** Net-new, key-only from birth — no legacy free-text hero URL ever existed. */
    private String heroImageUrl;
    private String websiteUrl;
    private String instagramHandle;
    private String tiktokHandle;
    private String country;
    private String contactEmail;
    private String vatId;
    private String taxNumber;
    private com.enunas.backend.brandpartner.SellerType sellerType;
    private java.time.LocalDate dateOfBirth;
    private String taxIdentificationNumber;
    private String businessRegistrationNumber;
    /** BZSt eVatR confirmation of vatId: when it ran and the raw answer (proof). */
    private java.time.Instant vatIdVerifiedAt;
    private String vatIdVerificationResult;
    /** Derived from addressCountry (DE ⇒ true). Drives the Inland/Ausland badge + reverse charge. */
    private boolean domestic;
    private boolean euBrand;
    private String legalName;
    private String addressStreet;
    private String addressPostalCode;
    private String addressCity;
    private String addressCountry;
    /** Nominated returns destination — null when the brand falls back to its §22f address. */
    private String returnRecipient;
    private String returnStreet;
    private String returnPostalCode;
    private String returnCity;
    private String returnCountry;
    private String returnInstructions;
    /**
     * The address returns are actually routed to, with the fallback already applied — what the
     * brand dashboard should display, so a brand can see the consequence of leaving it unset.
     */
    private String effectiveReturnAddress;
    /** GPSR defaults, overridable per product. */
    @JsonUnwrapped
    private EconomicOperators operators;
    /** GPSR defaults still missing, same rule as the create gate; empty = the brand can create products. */
    private List<String> missingSafetyDefaults;
    /** Whether the brand is emailed about each new paid order with its items. */
    private boolean notifyNewOrders;
    /** Sent to the brand itself and to admins (see the three-argument {@code from}); omitted elsewhere. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private ShippingProfileDto shippingProfile;
    private BrandStatus status;
    private boolean approved;
    private Long userId;
    private String userEmail;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public static BrandPartnerResponseDto from(BrandPartner brand, MediaUrlResolver mediaUrlResolver) {
        return builderFrom(brand, mediaUrlResolver).build();
    }

    /** With the stored shipping profile ({@code null} = none yet): for the brand itself and admins only. */
    public static BrandPartnerResponseDto from(BrandPartner brand, MediaUrlResolver mediaUrlResolver,
                                               BrandShippingProfile shippingProfile) {
        return builderFrom(brand, mediaUrlResolver).shippingProfile(ShippingProfileDto.of(shippingProfile)).build();
    }

    private static BrandPartnerResponseDtoBuilder builderFrom(BrandPartner brand, MediaUrlResolver mediaUrlResolver) {
        return BrandPartnerResponseDto.builder()
                .id(brand.getId())
                .brandName(brand.getBrandName())
                .slug(brand.getSlug())
                .firstName(brand.getFirstName())
                .lastName(brand.getLastName())
                .description(brand.getDescription())
                .logoUrl(mediaUrlResolver.resolve(brand.getLogoStorageKey()))
                .heroImageUrl(mediaUrlResolver.resolve(brand.getHeroStorageKey()))
                .websiteUrl(brand.getWebsiteUrl())
                .instagramHandle(brand.getInstagramHandle())
                .tiktokHandle(brand.getTiktokHandle())
                .country(brand.getCountry())
                .contactEmail(brand.getContactEmail())
                .vatId(brand.getVatId())
                .taxNumber(brand.getTaxNumber())
                .sellerType(brand.getSellerType())
                .dateOfBirth(brand.getDateOfBirth())
                .taxIdentificationNumber(brand.getTaxIdentificationNumber())
                .businessRegistrationNumber(brand.getBusinessRegistrationNumber())
                .vatIdVerifiedAt(brand.getVatIdVerifiedAt())
                .vatIdVerificationResult(brand.getVatIdVerificationResult())
                .domestic(brand.isDomestic())
                .euBrand(brand.isEuEstablished())
                .legalName(brand.getLegalName())
                .addressStreet(brand.getAddressStreet())
                .addressPostalCode(brand.getAddressPostalCode())
                .addressCity(brand.getAddressCity())
                .addressCountry(brand.getAddressCountry())
                .returnRecipient(brand.getReturnRecipient())
                .returnStreet(brand.getReturnStreet())
                .returnPostalCode(brand.getReturnPostalCode())
                .returnCity(brand.getReturnCity())
                .returnCountry(brand.getReturnCountry())
                .returnInstructions(brand.getReturnInstructions())
                .effectiveReturnAddress(BrandReturnAddress.of(brand).formatted())
                .operators(brand.getOperators())
                .missingSafetyDefaults(brand.missingSafetyDefaults())
                .notifyNewOrders(brand.isNotifyNewOrders())
                .status(brand.getStatus())
                .approved(brand.isApproved())
                .userId(brand.getUser() != null ? brand.getUser().getId() : null)
                .userEmail(brand.getUser() != null ? brand.getUser().getEmail() : null)
                .createdAt(brand.getCreatedAt())
                .updatedAt(brand.getUpdatedAt());
    }
}
