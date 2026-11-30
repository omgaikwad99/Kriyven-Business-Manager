package com.kriyven.invoicing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Pure GST arithmetic and validation. All money is rounded per line to paise (HALF_UP); the total to the rupee. */
public final class Gst {

    public static final Set<BigDecimal> RATES = Set.of(new BigDecimal("0"), new BigDecimal("0.1"), new BigDecimal("0.25"),
            new BigDecimal("1.5"), new BigDecimal("3"), new BigDecimal("5"), new BigDecimal("12"), new BigDecimal("18"),
            new BigDecimal("28"), new BigDecimal("40"));

    private static final Pattern GSTIN = Pattern.compile("^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$");
    private static final String CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal TWO_HUNDRED = new BigDecimal("200");

    private Gst() {
    }

    public record LineInput(BigDecimal quantity, BigDecimal unitPrice, BigDecimal discount, BigDecimal rate) {
    }

    public record LineAmounts(BigDecimal taxable, BigDecimal cgst, BigDecimal sgst, BigDecimal igst, BigDecimal total) {
    }

    public record Totals(List<LineAmounts> lines, BigDecimal taxable, BigDecimal cgst, BigDecimal sgst, BigDecimal igst,
                         BigDecimal roundOff, BigDecimal grandTotal) {
    }

    public static boolean allowedRate(BigDecimal rate) {
        return rate != null && RATES.stream().anyMatch(r -> r.compareTo(rate) == 0);
    }

    /** Intra-state supplies split tax into CGST + SGST (half each); inter-state supplies carry IGST. */
    public static Totals calculate(List<LineInput> lines, boolean intraState) {
        List<LineAmounts> out = new ArrayList<>();
        BigDecimal taxable = BigDecimal.ZERO;
        BigDecimal cgst = BigDecimal.ZERO;
        BigDecimal sgst = BigDecimal.ZERO;
        BigDecimal igst = BigDecimal.ZERO;
        for (LineInput l : lines) {
            BigDecimal gross = l.quantity().multiply(l.unitPrice());
            BigDecimal value = money(gross.subtract(l.discount() == null ? BigDecimal.ZERO : l.discount()));
            BigDecimal c = intraState ? money(value.multiply(l.rate()).divide(TWO_HUNDRED, 6, RoundingMode.HALF_UP)) : zero();
            BigDecimal s = c;
            BigDecimal i = intraState ? zero() : money(value.multiply(l.rate()).divide(HUNDRED, 6, RoundingMode.HALF_UP));
            out.add(new LineAmounts(value, c, s, i, value.add(c).add(s).add(i)));
            taxable = taxable.add(value);
            cgst = cgst.add(c);
            sgst = sgst.add(s);
            igst = igst.add(i);
        }
        BigDecimal exact = taxable.add(cgst).add(sgst).add(igst);
        BigDecimal grand = exact.setScale(0, RoundingMode.HALF_UP).setScale(2);
        return new Totals(out, money(taxable), money(cgst), money(sgst), money(igst), money(grand.subtract(exact)), grand);
    }

    public static BigDecimal money(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal zero() {
        return BigDecimal.ZERO.setScale(2);
    }

    /** Format and checksum check (GSTN mod-36 algorithm). */
    public static boolean validGstin(String gstin) {
        if (gstin == null || !GSTIN.matcher(gstin).matches() || !validStateCode(gstin.substring(0, 2))) {
            return false;
        }
        return checksum(gstin.substring(0, 14)) == gstin.charAt(14);
    }

    public static char checksum(String first14) {
        int sum = 0;
        for (int i = 0; i < 14; i++) {
            int value = CHARS.indexOf(first14.charAt(i));
            int product = value * (i % 2 == 0 ? 1 : 2);
            sum += product / 36 + product % 36;
        }
        return CHARS.charAt((36 - sum % 36) % 36);
    }

    /** 01-38 are Indian states and union territories; 97 is "Other Territory". */
    public static boolean validStateCode(String code) {
        if (code == null || !code.matches("^[0-9]{2}$")) {
            return false;
        }
        int n = Integer.parseInt(code);
        return (n >= 1 && n <= 38) || n == 97;
    }

    /** Indian financial year (April-March) as 4 digits, e.g. 2026-04-01 → "2627". */
    public static String financialYear(LocalDate date) {
        int start = date.getMonthValue() >= 4 ? date.getYear() : date.getYear() - 1;
        return String.format("%02d%02d", start % 100, (start + 1) % 100);
    }

    private static final String[] ONES = {"", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine",
            "Ten", "Eleven", "Twelve", "Thirteen", "Fourteen", "Fifteen", "Sixteen", "Seventeen", "Eighteen", "Nineteen"};
    private static final String[] TENS = {"", "", "Twenty", "Thirty", "Forty", "Fifty", "Sixty", "Seventy", "Eighty", "Ninety"};

    /** Indian numbering (lakh, crore): 125050.50 → "Rupees One Lakh Twenty Five Thousand Fifty and Fifty Paise Only". */
    public static String amountInWords(BigDecimal amount) {
        BigDecimal value = money(amount.abs());
        long rupees = value.longValue();
        int paise = value.remainder(BigDecimal.ONE).movePointRight(2).intValue();
        StringBuilder sb = new StringBuilder("Rupees ");
        sb.append(rupees == 0 ? "Zero" : indian(rupees));
        if (paise > 0) {
            sb.append(" and ").append(twoDigits(paise)).append(" Paise");
        }
        return sb.append(" Only").toString();
    }

    private static String indian(long n) {
        StringBuilder sb = new StringBuilder();
        long crore = n / 10_000_000;
        n %= 10_000_000;
        if (crore > 0) {
            sb.append(indian(crore)).append(" Crore ");
        }
        long lakh = n / 100_000;
        n %= 100_000;
        if (lakh > 0) {
            sb.append(twoDigits((int) lakh)).append(" Lakh ");
        }
        long thousand = n / 1000;
        n %= 1000;
        if (thousand > 0) {
            sb.append(twoDigits((int) thousand)).append(" Thousand ");
        }
        long hundred = n / 100;
        n %= 100;
        if (hundred > 0) {
            sb.append(ONES[(int) hundred]).append(" Hundred ");
        }
        if (n > 0) {
            sb.append(twoDigits((int) n));
        }
        return sb.toString().trim();
    }

    private static String twoDigits(int n) {
        if (n < 20) {
            return ONES[n];
        }
        return (TENS[n / 10] + " " + ONES[n % 10]).trim();
    }
}
