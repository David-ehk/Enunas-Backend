package com.enunas.backend.shipping;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfile;
import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfileRepository;
import com.enunas.backend.order.OrderItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FlatRateShippingCostServiceTest {

    @Mock private BrandShippingProfileRepository brandShippingProfileRepository;

    private FlatRateShippingCostService service;

    @BeforeEach
    void setUp() {
        service = new FlatRateShippingCostService(brandShippingProfileRepository);
        ReflectionTestUtils.setField(service, "defaultRate", new BigDecimal("4.99"));
    }

    private BrandPartner brand(long id) {
        return BrandPartner.builder().id(id).build();
    }

    @Test
    void noProfile_fallsBackToGlobalDefault() {
        when(brandShippingProfileRepository.findByBrandPartner_Id(1L)).thenReturn(Optional.empty());

        ShippingCostResult result = service.calculate(brand(1L), null, List.of());

        assertThat(result.amount()).isEqualByComparingTo("4.99");
        assertThat(result.method()).isEqualTo(ShippingCalculationMethod.GLOBAL_DEFAULT);
        assertThat(result.brandShippingProfileId()).isNull();
        assertThat(result.ruleVersion()).isEqualTo("flat-v2");
    }

    @Test
    void profileWithNullCost_fallsBackToGlobalDefault_butKeepsProfileId() {
        BrandShippingProfile profile = BrandShippingProfile.builder().id(55L).shippingCost(null).build();
        when(brandShippingProfileRepository.findByBrandPartner_Id(2L)).thenReturn(Optional.of(profile));

        ShippingCostResult result = service.calculate(brand(2L), null, List.of());

        assertThat(result.amount()).isEqualByComparingTo("4.99");
        assertThat(result.method()).isEqualTo(ShippingCalculationMethod.GLOBAL_DEFAULT);
        assertThat(result.brandShippingProfileId()).isEqualTo(55L);
    }

    @Test
    void profileWithZeroCost_isExplicitFreeShipping() {
        BrandShippingProfile profile = BrandShippingProfile.builder()
                .id(56L).shippingCost(new BigDecimal("0.00")).currency("EUR").build();
        when(brandShippingProfileRepository.findByBrandPartner_Id(3L)).thenReturn(Optional.of(profile));

        ShippingCostResult result = service.calculate(brand(3L), null, List.of());

        assertThat(result.amount()).isEqualByComparingTo("0.00");
        assertThat(result.method()).isEqualTo(ShippingCalculationMethod.BRAND_FREE_SHIPPING);
        assertThat(result.brandShippingProfileId()).isEqualTo(56L);
    }

    @Test
    void profileWithPositiveCost_isBrandFlatRate() {
        BrandShippingProfile profile = BrandShippingProfile.builder()
                .id(57L).shippingCost(new BigDecimal("6.99")).currency("EUR").build();
        when(brandShippingProfileRepository.findByBrandPartner_Id(4L)).thenReturn(Optional.of(profile));

        ShippingCostResult result = service.calculate(brand(4L), null, List.of());

        assertThat(result.amount()).isEqualByComparingTo("6.99");
        assertThat(result.method()).isEqualTo(ShippingCalculationMethod.BRAND_FLAT_RATE);
        assertThat(result.brandShippingProfileId()).isEqualTo(57L);
    }

    @Test
    void profileWithNegativeCost_isRejected_defensively() {
        BrandShippingProfile profile = BrandShippingProfile.builder()
                .id(59L).shippingCost(new BigDecimal("-5.00")).currency("EUR").build();
        when(brandShippingProfileRepository.findByBrandPartner_Id(6L)).thenReturn(Optional.of(profile));

        assertThatThrownBy(() -> service.calculate(brand(6L), null, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("negative");
    }

    @Test
    void negativeDefaultRate_failsFastAtStartup() {
        ReflectionTestUtils.setField(service, "defaultRate", new BigDecimal("-1.00"));

        assertThatThrownBy(service::validateDefaultRate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("default-rate");
    }

    private List<OrderItem> items(String... grossAfterDiscount) {
        return java.util.Arrays.stream(grossAfterDiscount)
                .map(g -> OrderItem.builder().customerGrossAfterDiscount(new BigDecimal(g)).build())
                .toList();
    }

    private void thresholdProfile(long brandId) {
        BrandShippingProfile profile = BrandShippingProfile.builder().id(70L)
                .shippingCost(new BigDecimal("5.00")).freeShippingThreshold(new BigDecimal("100.00"))
                .currency("EUR").build();
        when(brandShippingProfileRepository.findByBrandPartner_Id(brandId)).thenReturn(Optional.of(profile));
    }

    @Test
    void subtotalBelowThreshold_chargesFlatRate() {
        thresholdProfile(7L);
        ShippingCostResult r = service.calculate(brand(7L), null, items("60.00", "39.99"));
        assertThat(r.amount()).isEqualByComparingTo("5.00");
        assertThat(r.method()).isEqualTo(ShippingCalculationMethod.BRAND_FLAT_RATE);
    }

    @Test
    void subtotalEqualToThreshold_isFree() {
        thresholdProfile(7L);
        ShippingCostResult r = service.calculate(brand(7L), null, items("60.00", "40.00"));
        assertThat(r.amount()).isEqualByComparingTo("0.00");
        assertThat(r.method()).isEqualTo(ShippingCalculationMethod.BRAND_FREE_SHIPPING_THRESHOLD);
        assertThat(r.brandShippingProfileId()).isEqualTo(70L);
    }

    @Test
    void subtotalAboveThreshold_isFree() {
        thresholdProfile(7L);
        ShippingCostResult r = service.calculate(brand(7L), null, items("150.00"));
        assertThat(r.amount()).isEqualByComparingTo("0.00");
        assertThat(r.method()).isEqualTo(ShippingCalculationMethod.BRAND_FREE_SHIPPING_THRESHOLD);
    }

    @Test
    void thresholdOnProfileWithoutFlatRate_fallsBackToDefaultBelowThreshold_freeAbove() {
        BrandShippingProfile profile = BrandShippingProfile.builder().id(71L)
                .freeShippingThreshold(new BigDecimal("50.00")).build();
        when(brandShippingProfileRepository.findByBrandPartner_Id(8L)).thenReturn(Optional.of(profile));
        assertThat(service.calculate(brand(8L), null, items("49.99")).amount()).isEqualByComparingTo("4.99");
        assertThat(service.calculate(brand(8L), null, items("50.00")).method())
                .isEqualTo(ShippingCalculationMethod.BRAND_FREE_SHIPPING_THRESHOLD);
    }

    @Test
    void publicTerms_isBrandRateElseDefault_plusThreshold() {
        when(brandShippingProfileRepository.findByBrandPartner_Id(1L)).thenReturn(Optional.empty());
        when(brandShippingProfileRepository.findByBrandPartner_Id(2L)).thenReturn(Optional.of(
                BrandShippingProfile.builder().build()));
        when(brandShippingProfileRepository.findByBrandPartner_Id(3L)).thenReturn(Optional.of(
                BrandShippingProfile.builder().shippingCost(new BigDecimal("6.50"))
                        .freeShippingThreshold(new BigDecimal("50.00")).build()));

        assertThat(service.publicTerms(1L).cost()).isEqualByComparingTo("4.99");
        assertThat(service.publicTerms(1L).freeShippingThreshold()).isNull();
        assertThat(service.publicTerms(2L).cost()).isEqualByComparingTo("4.99");
        assertThat(service.publicTerms(3L).cost()).isEqualByComparingTo("6.50");
        assertThat(service.publicTerms(3L).freeShippingThreshold()).isEqualByComparingTo("50.00");
    }
}
