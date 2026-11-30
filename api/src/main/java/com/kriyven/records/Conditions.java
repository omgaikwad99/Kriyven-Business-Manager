package com.kriyven.records;

import com.fasterxml.jackson.databind.JsonNode;
import com.kriyven.config.FieldValues;
import com.kriyven.config.model.BusinessConfig.ConditionDef;
import java.math.BigDecimal;
import java.util.List;

/** Evaluates allowlisted condition operators against a record's data (with {@code stage} as a pseudo-field). */
public final class Conditions {

    private Conditions() {
    }

    public static boolean all(List<ConditionDef> conditions, JsonNode data) {
        for (ConditionDef c : conditions) {
            if (!test(c, data.get(c.field()))) {
                return false;
            }
        }
        return true;
    }

    public static boolean test(ConditionDef c, JsonNode actual) {
        return switch (c.op()) {
            case "empty" -> FieldValues.isEmpty(actual);
            case "notEmpty" -> !FieldValues.isEmpty(actual);
            case "eq" -> matches(actual, c.value());
            case "neq" -> !matches(actual, c.value());
            case "in" -> {
                if (c.value() == null || !c.value().isArray()) {
                    yield false;
                }
                for (JsonNode option : c.value()) {
                    if (matches(actual, option)) {
                        yield true;
                    }
                }
                yield false;
            }
            case "gt", "gte", "lt", "lte" -> compare(c.op(), actual, c.value());
            default -> false;
        };
    }

    static boolean matches(JsonNode actual, JsonNode expected) {
        if (FieldValues.isEmpty(actual)) {
            return expected == null || expected.isNull();
        }
        if (expected == null || expected.isNull()) {
            return false;
        }
        if (actual.isArray()) {
            for (JsonNode a : actual) {
                if (matches(a, expected)) {
                    return true;
                }
            }
            return false;
        }
        if (actual.isBoolean() || expected.isBoolean()) {
            return actual.isBoolean() && expected.isBoolean() && actual.asBoolean() == expected.asBoolean();
        }
        BigDecimal a = actual.isNumber() ? actual.decimalValue() : null;
        BigDecimal b = expected.isNumber() ? expected.decimalValue() : FieldValues.decimal(expected);
        if (a != null && b != null) {
            return a.compareTo(b) == 0;
        }
        return actual.asText().equals(expected.asText());
    }

    private static boolean compare(String op, JsonNode actual, JsonNode expected) {
        if (FieldValues.isEmpty(actual) || expected == null || expected.isNull()) {
            return false;
        }
        int cmp;
        BigDecimal a = FieldValues.decimal(actual);
        BigDecimal b = FieldValues.decimal(expected);
        if (a != null && b != null) {
            cmp = a.compareTo(b);
        } else if (actual.isTextual() && expected.isTextual()) {
            cmp = actual.asText().compareTo(expected.asText());
        } else {
            return false;
        }
        return switch (op) {
            case "gt" -> cmp > 0;
            case "gte" -> cmp >= 0;
            case "lt" -> cmp < 0;
            default -> cmp <= 0;
        };
    }
}
