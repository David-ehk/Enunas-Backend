package com.enunas.backend.settlement;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.ledger.LedgerRepository.PeriodAggregate;
import com.enunas.backend.settlement.dto.SettlementRowDto;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** ISS-0042: the admin screen must tell an EU brand (reverse charge, ZM) from a non-EU one (no ZM). */
class SettlementRowDtoTest {

    @ParameterizedTest
    @CsvSource({"DE,true", "FR,true", "CH,false", "GB,false"})
    void rowSaysWhetherTheBrandIsInTheEu(String country, boolean eu) {
        BrandPartner brand = BrandPartner.builder().addressCountry(country).build();

        SettlementRowDto row = SettlementRowDto.from(mock(PeriodAggregate.class), brand);

        assertThat(row.getEuBrand()).isEqualTo(eu);
    }
}
