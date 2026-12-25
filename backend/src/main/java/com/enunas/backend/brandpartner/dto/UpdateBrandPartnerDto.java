package com.enunas.backend.brandpartner.dto;

import com.enunas.backend.product.dto.EconomicOperatorsRequest;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import jakarta.validation.Valid;
import com.enunas.backend.validation.NoHtml;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.hibernate.validator.constraints.URL;

@Data
public class UpdateBrandPartnerDto {

    @Size(max = 5000)
    @NoHtml
    private String description;

    @Size(max = 512)
    private String logoStorageKey;

    @Size(max = 512)
    private String heroStorageKey;

    @Size(max = 255)
    @URL
    private String websiteUrl;

    @Size(max = 30)
    @Pattern(regexp = "^[A-Za-z0-9._]*$", message = "must contain only letters, digits, . and _")
    private String instagramHandle;

    @Size(max = 30)
    @Pattern(regexp = "^[A-Za-z0-9._]*$", message = "must contain only letters, digits, . and _")
    private String tiktokHandle;

    @Pattern(regexp = "[A-Za-z]{2}", message = "must be a two-letter country code")
    private String country;

    @Email
    private String contactEmail;

    @Size(max = 32)
    private String vatId;

    @Size(max = 32)
    private String taxNumber;

    private com.enunas.backend.brandpartner.SellerType sellerType;

    @Size(max = 64)
    private String taxIdentificationNumber;

    private java.time.LocalDate dateOfBirth;

    @Size(max = 64)
    private String businessRegistrationNumber;

    // §22f supplier legal name + address — optional on update (null = keep current).
    @Size(max = 255)
    @NoHtml
    private String legalName;

    @Size(max = 255)
    @NoHtml
    private String addressStreet;

    @Size(max = 16)
    @NoHtml
    private String addressPostalCode;

    @Size(max = 128)
    @NoHtml
    private String addressCity;

    @Pattern(regexp = "[A-Za-z]{2}", message = "must be a two-letter country code")
    private String addressCountry;

    // Returns destination — optional on update (null = keep current). Brands self-serve this via
    // PATCH /brandpartner/me: moving warehouses must not require an admin. Returns already in
    // flight are unaffected, because they snapshot the address at request time.
    @Size(max = 255)
    @NoHtml
    private String returnRecipient;

    @Size(max = 255)
    @NoHtml
    private String returnStreet;

    @Size(max = 16)
    @NoHtml
    private String returnPostalCode;

    @Size(max = 128)
    @NoHtml
    private String returnCity;

    @Size(min = 2, max = 2)
    private String returnCountry;

    @Size(max = 2000)
    @NoHtml
    private String returnInstructions;

    // Email on every new paid order with this brand's items; null = keep current.
    private Boolean notifyNewOrders;

    /** Delivery time in working days, shown as the expected arrival date; null = keep current. */
    @Min(1)
    @Max(60)
    private Integer avgShippingDays;

    @JsonUnwrapped
    @Valid
    private EconomicOperatorsRequest operators = EconomicOperatorsRequest.EMPTY;

}
