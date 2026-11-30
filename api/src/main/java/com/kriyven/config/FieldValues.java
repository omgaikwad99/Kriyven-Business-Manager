package com.kriyven.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.DecimalNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.TextNode;
import com.kriyven.config.model.BusinessConfig.FieldDef;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Type-checks and normalizes a single field value according to its {@link FieldDef}. */
public final class FieldValues {

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9][0-9 \\-]{5,19}$");
    private static final BigDecimal MAX_ABS = new BigDecimal("1E13");

    private FieldValues() {
    }

    public record Checked(JsonNode value, String error) {
        static Checked ok(JsonNode value) {
            return new Checked(value, null);
        }

        static Checked fail(String error) {
            return new Checked(null, error);
        }

        public boolean failed() {
            return error != null;
        }
    }

    public static boolean isEmpty(JsonNode v) {
        return v == null || v.isNull() || v.isMissingNode()
                || (v.isTextual() && v.asText().isBlank())
                || (v.isArray() && v.isEmpty());
    }

    /** "Has a value" in the workflow sense: booleans must be true, other values non-empty. */
    public static boolean hasValue(FieldDef field, JsonNode v) {
        if (isEmpty(v)) {
            return false;
        }
        return !"boolean".equals(field.type()) || v.asBoolean(false);
    }

    public static BigDecimal decimal(JsonNode v) {
        if (v == null || v.isNull() || v.isMissingNode()) {
            return null;
        }
        if (v.isNumber()) {
            return v.decimalValue();
        }
        if (v.isTextual()) {
            try {
                return new BigDecimal(v.asText().trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /** Returns a normalized value, {@code null} value for "empty", or an error message. */
    public static Checked check(FieldDef f, JsonNode v) {
        if (isEmpty(v)) {
            return Checked.ok(null);
        }
        String type = f.type() == null ? "" : f.type();
        return switch (type) {
            case "text", "longText" -> text(f, v, "text".equals(type) ? 200 : 2000);
            case "email" -> pattern(v, EMAIL, 254, "must be a valid email address");
            case "phone" -> pattern(v, PHONE, 20, "must be a valid phone number");
            case "number", "money" -> number(f, v, "money".equals(type));
            case "date" -> date(v);
            case "boolean" -> v.isBoolean() ? Checked.ok(BooleanNode.valueOf(v.asBoolean())) : Checked.fail("must be true or false");
            case "select" -> select(f, v);
            case "multiSelect" -> multiSelect(f, v);
            case "reference" -> reference(v);
            case "computed", "rollup" -> Checked.fail("is calculated automatically and cannot be set");
            default -> Checked.fail("has unsupported type '" + type + "'");
        };
    }

    private static Checked text(FieldDef f, JsonNode v, int defaultMax) {
        if (!v.isTextual()) {
            return Checked.fail("must be text");
        }
        String s = v.asText().strip();
        int max = f.maxLength() == null ? defaultMax : f.maxLength();
        if (s.length() > max) {
            return Checked.fail("must be at most " + max + " characters");
        }
        return Checked.ok(TextNode.valueOf(s));
    }

    private static Checked pattern(JsonNode v, Pattern pattern, int max, String message) {
        if (!v.isTextual()) {
            return Checked.fail(message);
        }
        String s = v.asText().strip();
        if (s.length() > max || !pattern.matcher(s).matches()) {
            return Checked.fail(message);
        }
        return Checked.ok(TextNode.valueOf(s));
    }

    private static Checked number(FieldDef f, JsonNode v, boolean money) {
        BigDecimal d = (v.isNumber() || v.isTextual()) ? decimal(v) : null;
        if (d == null) {
            return Checked.fail("must be a number");
        }
        if (d.abs().compareTo(MAX_ABS) >= 0) {
            return Checked.fail("is too large");
        }
        int maxScale = money ? 2 : 4;
        if (d.stripTrailingZeros().scale() > maxScale) {
            return Checked.fail("must have at most " + maxScale + " decimal places");
        }
        if (f.min() != null && d.compareTo(f.min()) < 0) {
            return Checked.fail("must be at least " + f.min().toPlainString());
        }
        if (f.max() != null && d.compareTo(f.max()) > 0) {
            return Checked.fail("must be at most " + f.max().toPlainString());
        }
        BigDecimal normalized = money ? d.setScale(2, RoundingMode.UNNECESSARY) : stripped(d);
        return Checked.ok(DecimalNode.valueOf(normalized));
    }

    private static BigDecimal stripped(BigDecimal d) {
        BigDecimal s = d.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    private static Checked date(JsonNode v) {
        if (!v.isTextual()) {
            return Checked.fail("must be a date (YYYY-MM-DD)");
        }
        try {
            LocalDate d = LocalDate.parse(v.asText().strip());
            if (d.getYear() < 1900 || d.getYear() > 2200) {
                return Checked.fail("must be a realistic date");
            }
            return Checked.ok(TextNode.valueOf(d.toString()));
        } catch (DateTimeParseException e) {
            return Checked.fail("must be a date (YYYY-MM-DD)");
        }
    }

    private static Checked select(FieldDef f, JsonNode v) {
        if (!v.isTextual() || f.option(v.asText()).isEmpty()) {
            return Checked.fail("must be one of the configured options");
        }
        return Checked.ok(TextNode.valueOf(v.asText()));
    }

    private static Checked multiSelect(FieldDef f, JsonNode v) {
        if (!v.isArray()) {
            return Checked.fail("must be a list of options");
        }
        ArrayNode out = JsonNodeFactory.instance.arrayNode();
        Set<String> seen = new HashSet<>();
        for (JsonNode item : v) {
            if (!item.isTextual() || f.option(item.asText()).isEmpty()) {
                return Checked.fail("must only contain configured options");
            }
            if (seen.add(item.asText())) {
                out.add(item.asText());
            }
        }
        return Checked.ok(out);
    }

    private static Checked reference(JsonNode v) {
        if (!v.isTextual()) {
            return Checked.fail("must be a record id");
        }
        try {
            return Checked.ok(TextNode.valueOf(UUID.fromString(v.asText().trim()).toString()));
        } catch (IllegalArgumentException e) {
            return Checked.fail("must be a record id");
        }
    }
}
