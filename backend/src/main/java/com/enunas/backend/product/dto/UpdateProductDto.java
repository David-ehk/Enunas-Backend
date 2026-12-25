package com.enunas.backend.product.dto;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import jakarta.validation.Valid;
import com.enunas.backend.product.Gender;
import com.enunas.backend.product.ProductCatalogueCategory;
import com.enunas.backend.product.ProductCategory;
import com.enunas.backend.product.ProductStatus;
import com.enunas.backend.product.ProductType;
import com.enunas.backend.validation.NoHtml;
import jakarta.validation.constraints.*;
import lombok.Data;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * All fields are optional — null means "keep current value".
 * CatalogueCategory rules (CLOTHING requires 1–3 values) are enforced in the service layer
 * because validation depends on the current persisted category when only one field is patched.
 */
@Data
public class UpdateProductDto {

    /** Unlike {@code @NotBlank}, lets null through: absent means "keep", blank would erase. */
    private static final String NOT_BLANK = "(?s).*\\S.*";

    @Size(max = 255)
    @NoHtml
    private String name;

    @Pattern(regexp = NOT_BLANK, message = "must not be blank")
    @Size(max = 5000)
    @NoHtml
    private String description;

    @Size(max = 5000)
    @NoHtml
    private String inspirationStory;

    private ProductCategory category;

    private List<ProductCatalogueCategory> catalogueCategory;

    private ProductType productType;

    private Gender gender;

    @Pattern(regexp = NOT_BLANK, message = "must not be blank")
    @Size(max = 255)
    @NoHtml
    private String material;

    @Pattern(regexp = NOT_BLANK, message = "must not be blank")
    @Size(max = 100)
    @NoHtml
    private String originCountry;

    @Pattern(regexp = NOT_BLANK, message = "must not be blank")
    @Size(max = 2000)
    @NoHtml
    private String careInstructions;

    @Size(max = 255)
    @NoHtml
    private String collectionName;

    private LocalDate releaseDate;

    // Fixed platform-wide return window (AGB §6, mails, storefront all say 14) — the field stays so
    // existing clients that send it keep working, but only 14 is accepted.
    @Min(14)
    @Max(14)
    private Integer returnPeriodDays;

    private Boolean completeTheLookEnabled;

    private Set<Long> completeTheLookProductIds;

    /**
     * Optional lifecycle change. A brand may set ACTIVE, INACTIVE or ARCHIVED — see
     * {@code ProductService.applyBrandStatusChange}, which also refuses every change while an
     * admin has the product suspended or rejected. The admin route ({@code AdminService.updateProduct}) accepts any
     * status. Absent this field, the ARCHIVED that {@code deleteProduct}'s own 409 recommends was
     * rejected as an unknown property.
     */
    private ProductStatus status;

    private Long sizeChartId;

    private com.enunas.backend.sizechart.GarmentKind garmentKind;

    private com.enunas.backend.sizechart.Fit fit;

    /** True detaches the chart. Needed because a null sizeChartId means "keep current value". */
    private Boolean clearSizeChart;

    @JsonUnwrapped
    @Valid
    private EconomicOperatorsRequest operators = EconomicOperatorsRequest.EMPTY;

    @Size(max = 4000)
    @NoHtml
    private String safetyInformation;

    @Min(1)
    @Max(30)
    private Integer producerGuaranteeYears;
}
