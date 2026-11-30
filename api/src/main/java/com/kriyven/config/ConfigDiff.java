package com.kriyven.config;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Human-readable structural diff between two configurations. Arrays of objects identified by {@code key} or
 * {@code code} are compared by identity, so paths read like {@code entities.order.fields.amount}.
 */
public final class ConfigDiff {

    public record Entry(String path, String change, JsonNode before, JsonNode after) {
    }

    private ConfigDiff() {
    }

    public static List<Entry> diff(JsonNode before, JsonNode after) {
        List<Entry> out = new ArrayList<>();
        walk("", before, after, out);
        return out;
    }

    private static boolean absent(JsonNode n) {
        return n == null || n.isNull() || n.isMissingNode();
    }

    private static void walk(String path, JsonNode a, JsonNode b, List<Entry> out) {
        if (absent(a) && absent(b)) {
            return;
        }
        if (absent(a)) {
            out.add(new Entry(display(path), "added", null, b));
            return;
        }
        if (absent(b)) {
            out.add(new Entry(display(path), "removed", a, null));
            return;
        }
        if (a.equals(b)) {
            return;
        }
        if (a.isObject() && b.isObject()) {
            Set<String> names = new LinkedHashSet<>();
            a.fieldNames().forEachRemaining(names::add);
            b.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                walk(join(path, name), a.get(name), b.get(name), out);
            }
            return;
        }
        if (a.isArray() && b.isArray()) {
            Map<String, JsonNode> left = keyed(a);
            Map<String, JsonNode> right = keyed(b);
            if (left != null && right != null) {
                Set<String> keys = new LinkedHashSet<>(left.keySet());
                keys.addAll(right.keySet());
                for (String k : keys) {
                    walk(join(path, k), left.get(k), right.get(k), out);
                }
                List<String> commonBefore = new ArrayList<>(left.keySet());
                commonBefore.retainAll(right.keySet());
                List<String> commonAfter = new ArrayList<>(right.keySet());
                commonAfter.retainAll(left.keySet());
                if (!commonBefore.equals(commonAfter)) {
                    out.add(new Entry(display(path), "reordered", null, null));
                }
                return;
            }
        }
        out.add(new Entry(display(path), "changed", a, b));
    }

    private static Map<String, JsonNode> keyed(JsonNode array) {
        Map<String, JsonNode> map = new LinkedHashMap<>();
        for (Iterator<JsonNode> it = array.elements(); it.hasNext(); ) {
            JsonNode el = it.next();
            if (!el.isObject()) {
                return null;
            }
            JsonNode id = el.hasNonNull("key") ? el.get("key") : el.get("code");
            if (id == null || !id.isTextual() || map.containsKey(id.asText())) {
                return null;
            }
            map.put(id.asText(), el);
        }
        return map;
    }

    private static String join(String path, String name) {
        return path.isEmpty() ? name : path + "." + name;
    }

    private static String display(String path) {
        return path.isEmpty() ? "$" : path;
    }
}
