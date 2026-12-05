package com.netguardian.analytics.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CsvCellTest {

    @Test
    void formulasAreNeutralisedAndSeparatorsQuoted() {
        assertThat(AnalyticsController.cell("=HYPERLINK(1)")).isEqualTo("'=HYPERLINK(1)");
        assertThat(AnalyticsController.cell("+cmd")).isEqualTo("'+cmd");
        assertThat(AnalyticsController.cell(-3.5)).isEqualTo("-3.5");
        assertThat(AnalyticsController.cell("a,b")).isEqualTo("\"a,b\"");
        assertThat(AnalyticsController.cell("say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"");
        assertThat(AnalyticsController.cell(null)).isEmpty();
    }
}
