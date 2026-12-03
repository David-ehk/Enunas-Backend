package com.enunas.backend.business.shared;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CsvCellsTest {

    @Test
    void formulaStartsGetApostropheprefix() {
        assertThat(CsvCells.cell("=SUM(A1)")).startsWith("'=");
        assertThat(CsvCells.cell("+49")).startsWith("'+");
        assertThat(CsvCells.cell("-1")).startsWith("'-");
        assertThat(CsvCells.cell("@x")).startsWith("'@");
        assertThat(CsvCells.cell("\tx")).startsWith("'");
    }

    @Test
    void specialCharsAreQuoted() {
        assertThat(CsvCells.cell("a,b")).isEqualTo("\"a,b\"");
        assertThat(CsvCells.cell("say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"");
        assertThat(CsvCells.cell("a\nb")).isEqualTo("\"a\nb\"");
    }

    @Test
    void nullIsEmptyAndPlainIsUnchanged() {
        assertThat(CsvCells.cell(null)).isEmpty();
        assertThat(CsvCells.cell("plain")).isEqualTo("plain");
    }

    @Test
    void numberKeepsNegativeSignWithoutPrefix() {
        assertThat(CsvCells.number(new java.math.BigDecimal("-5.00"))).isEqualTo("-5.00");
        assertThat(CsvCells.number(new java.math.BigDecimal("1E+2"))).isEqualTo("100");
        assertThat(CsvCells.number(null)).isEmpty();
    }
}
