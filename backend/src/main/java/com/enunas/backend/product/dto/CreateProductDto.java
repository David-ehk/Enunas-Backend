package com.enunas.backend.product.dto;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import jakarta.validation.Valid;
import com.enunas.backend.product.Gender;
import com.enunas.backend.product.ProductCatalogueCategory;
import com.enunas.backend.product.ProductCategory;
import com.enunas.backend.product.ProductType;
import com.enunas.backend.product.validation.CatalogueCategoryAware;
import com.enunas.backend.product.validation.ValidCatalogueCategory;
import com.enunas.backend.validation.NoHtml;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

@Data
@ValidCatalogueCategory
public class CreateProductDto implements CatalogueCategoryAware {

    @NotBlank
    @Size(max = 255)
    @NoHtml
    private String name;

    @NotBlank(message = "must not be blank")
    @Size(max = 5000)
    @NoHtml
    private String description;

    @Size(max = 5000)
    @NoHtml
    private String inspirationStory;

    @NotNull
    private ProductCategory category;

    /**
     * Required when category == CLOTHING (1–3 values). Optional otherwise.
     * Validated by {@link com.enunas.backend.product.validation.CatalogueCategoryValidator}.
     */
    private List<ProductCatalogueCategory> catalogueCategory;

    @NotNull
    private ProductType productType;

    @NotNull
    private Gender gender;

    @NotBlank(message = "must not be blank")
    @Size(max = 255)
    @NoHtml
    private String material;

    @NotBlank(message = "must not be blank")
    @Size(max = 100)
    @NoHtml
    private String originCountry;

    @NotBlank(message = "must not be blank")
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
    private int returnPeriodDays = 14;

    @NotEmpty
    @Valid
    private List<ProductVariantDto> variants;

    /** If true, completeTheLookProductIds must contain 1–4 distinct product IDs. */
    private Boolean completeTheLookEnabled = false;

    private Long sizeChartId;

    private com.enunas.backend.sizechart.GarmentKind garmentKind;

    private com.enunas.backend.sizechart.Fit fit;

    /** IDs of related products shown in "Complete The Look". Validated in service. */
    private Set<Long> completeTheLookProductIds;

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
