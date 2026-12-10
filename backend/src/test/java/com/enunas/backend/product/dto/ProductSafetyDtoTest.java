package com.enunas.backend.product.dto;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.dto.UpdateBrandPartnerDto;
import com.enunas.backend.product.EconomicOperators;
import com.enunas.backend.product.Product;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ProductSafetyDtoTest {

    private static BrandPartner brand(String country) {
        return BrandPartner.builder().addressCountry(country)
                .operators(new EconomicOperators("Brand GmbH", "Str 1, Berlin", "m@brand.de", null, null, null))
                .build();
    }

    private static Product product(BrandPartner b, String manufacturerName) {
        return Product.builder().brand(b)
                .operators(new EconomicOperators(manufacturerName, null, null, null, null, null)).build();
    }

    @Test
    void productOverrideWinsOverBrandDefault() {
        Product p = product(brand("DE"), "Other Ltd");
        ProductSafetyDto s = ProductSafetyDto.resolve(p);
        assertThat(s.manufacturerName()).isEqualTo("Other Ltd");
        assertThat(s.manufacturerAddress()).isEqualTo("Str 1, Berlin");
    }

    @Test
    void blankProductValueFallsBackToBrand() {
        Product p = product(brand("DE"), "  ");
        assertThat(ProductSafetyDto.resolve(p).manufacturerName()).isEqualTo("Brand GmbH");
    }

    @Test
    void euBrandIsCompleteWithoutEuResponsible() {
        ProductSafetyDto s = ProductSafetyDto.resolve(Product.builder().brand(brand("DE")).build());
        assertThat(s.complete()).isTrue();
        assertThat(Product.builder().brand(brand("DE")).build().missingSafetyFields()).isEmpty();
    }

    @Test
    void nonEuBrandNeedsEuResponsible() {
        ProductSafetyDto s = ProductSafetyDto.resolve(Product.builder().brand(brand("CN")).build());
        assertThat(s.complete()).isFalse();
        assertThat(Product.builder().brand(brand("CN")).build().missingSafetyFields())
                .containsExactly("euResponsibleName", "euResponsibleAddress", "euResponsibleEmail");
    }

    @Test
    void legacyCountryUsedWhenAddressCountryBlank() {
        BrandPartner b = brand(null);
        b.setCountry("DE");
        assertThat(ProductSafetyDto.resolve(Product.builder().brand(b).build()).complete()).isTrue();
    }

    @Test
    void missingEmailIsListed() {
        BrandPartner b = brand("DE");
        b.getOperators().setManufacturerEmail(null);
        ProductSafetyDto s = ProductSafetyDto.resolve(Product.builder().brand(b).build());
        assertThat(s.complete()).isFalse();
        assertThat(Product.builder().brand(b).build().missingSafetyFields()).containsExactly("manufacturerEmail");
    }

    @Test
    void invalidBrandEmailIsRejected() {
        UpdateBrandPartnerDto dto = new UpdateBrandPartnerDto();
        dto.setOperators(new EconomicOperatorsRequest(null, null, "not-an-email", null, null, null));
        try (var f = Validation.buildDefaultValidatorFactory()) {
            assertThat(f.getValidator().validate(dto)).isNotEmpty();
        }
    }

    @Test
    void guaranteeYearsAbove30IsRejected() {
        CreateProductDto dto = new CreateProductDto();
        dto.setProducerGuaranteeYears(31);
        try (var f = Validation.buildDefaultValidatorFactory()) {
            assertThat(f.getValidator().validate(dto))
                    .anyMatch(v -> "producerGuaranteeYears".equals(v.getPropertyPath().toString()));
        }
    }

    @Test
    void flatJsonBindsIntoUnwrappedOperatorsAndStillValidates() {
        var mapper = new tools.jackson.databind.ObjectMapper();
        UpdateProductDto ok = mapper.readValue(
                "{\"name\":\"X\",\"manufacturerName\":\"Acme\",\"euResponsibleEmail\":\"e@x.de\"}", UpdateProductDto.class);
        assertThat(ok.getOperators().manufacturerName()).isEqualTo("Acme");
        assertThat(ok.getOperators().euResponsibleEmail()).isEqualTo("e@x.de");

        UpdateProductDto bad = mapper.readValue("{\"manufacturerEmail\":\"nope\"}", UpdateProductDto.class);
        try (var f = Validation.buildDefaultValidatorFactory()) {
            assertThat(f.getValidator().validate(bad)).isNotEmpty();
        }
    }
}
