package com.kriyven.invoicing;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class GstTest {

    private static Gst.LineInput line(String qty, String price, String rate) {
        return new Gst.LineInput(new BigDecimal(qty), new BigDecimal(price), BigDecimal.ZERO, new BigDecimal(rate));
    }

    @Test
    void intraStateSplitsTaxIntoCentralAndStateHalves() {
        Gst.Totals t = Gst.calculate(List.of(line("2", "1000", "18")), true);
        assertThat(t.taxable()).isEqualByComparingTo("2000");
        assertThat(t.cgst()).isEqualByComparingTo("180");
        assertThat(t.sgst()).isEqualByComparingTo("180");
        assertThat(t.igst()).isEqualByComparingTo("0");
        assertThat(t.grandTotal()).isEqualByComparingTo("2360");
    }

    @Test
    void interStateChargesIntegratedTax() {
        Gst.Totals t = Gst.calculate(List.of(line("1", "1000", "12")), false);
        assertThat(t.igst()).isEqualByComparingTo("120");
        assertThat(t.cgst()).isEqualByComparingTo("0");
        assertThat(t.grandTotal()).isEqualByComparingTo("1120");
    }

    @Test
    void roundsPerLineToPaiseAndTotalToRupee() {
        Gst.Totals t = Gst.calculate(List.of(line("3", "33.33", "5")), true);
        assertThat(t.taxable()).isEqualByComparingTo("99.99");
        assertThat(t.cgst()).isEqualByComparingTo("2.50");
        assertThat(t.grandTotal()).isEqualByComparingTo("105.00");
        assertThat(t.roundOff()).isEqualByComparingTo("0.01");
    }

    @Test
    void amountInWordsUsesLakhAndCrore() {
        assertThat(Gst.amountInWords(new BigDecimal("125050.50")))
                .isEqualTo("Rupees One Lakh Twenty Five Thousand Fifty and Fifty Paise Only");
        assertThat(Gst.amountInWords(new BigDecimal("23456789")))
                .isEqualTo("Rupees Two Crore Thirty Four Lakh Fifty Six Thousand Seven Hundred Eighty Nine Only");
        assertThat(Gst.amountInWords(BigDecimal.ZERO)).isEqualTo("Rupees Zero Only");
    }

    @Test
    void validatesGstinChecksumAndStateCode() {
        assertThat(Gst.validGstin("27AAPFU0939F1ZV")).isTrue();
        assertThat(Gst.validGstin("27AAPFU0939F1ZW")).isFalse();
        String fictional = "27ABCDE1234F1Z";
        assertThat(Gst.validGstin(fictional + Gst.checksum(fictional))).isTrue();
        String badState = "99ABCDE1234F1Z";
        assertThat(Gst.validGstin(badState + Gst.checksum(badState))).isFalse();
        assertThat(Gst.validGstin("27abcde1234f1z0")).isFalse();
    }

    @Test
    void financialYearStartsInApril() {
        assertThat(Gst.financialYear(LocalDate.of(2026, 3, 31))).isEqualTo("2526");
        assertThat(Gst.financialYear(LocalDate.of(2026, 4, 1))).isEqualTo("2627");
    }
}
