package com.kriyven.inventory;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;

/** Quantities per stocking unit for the smaller units supported by inventory entry. */
public final class StockUnits {
    private StockUnits() {}

    private static final Map<String, Map<String, Integer>> PER_UNIT = Map.of(
            "kg", Map.of("g", 1000, "mg", 1_000_000), "g", Map.of("mg", 1000),
            "ream", Map.of("sheet", 500), "l", Map.of("ml", 1000));

    /** A missing unit means the item's stocking unit. Unknown package sizes need human review. */
    public static BigDecimal divisor(String entered, String stock, String stockLabel) {
        if (entered == null || entered.isBlank()) return BigDecimal.ONE;
        String source = canonical(entered);
        String target = canonical(stock);
        if (source.equals(target) || source.equals(canonical(stockLabel))) return BigDecimal.ONE;
        Integer factor = PER_UNIT.getOrDefault(target, Map.of()).get(source);
        return factor == null ? null : BigDecimal.valueOf(factor);
    }

    private static String canonical(String unit) {
        String word = unit == null ? "" : unit.strip().toLowerCase(Locale.ROOT);
        return switch (word) {
            case "kilogram", "kilograms", "kgs" -> "kg";
            case "gram", "grams", "gm", "gms" -> "g";
            case "milligram", "milligrams" -> "mg";
            case "litre", "litres", "liter", "liters", "ltr" -> "l";
            case "millilitre", "millilitres", "milliliter", "milliliters" -> "ml";
            case "reams" -> "ream";
            case "sheets" -> "sheet";
            case "piece", "pieces", "pc" -> "pcs";
            case "bags" -> "bag";
            case "boxes" -> "box";
            case "packs" -> "pack";
            case "numbers", "number" -> "nos";
            default -> word;
        };
    }
}
