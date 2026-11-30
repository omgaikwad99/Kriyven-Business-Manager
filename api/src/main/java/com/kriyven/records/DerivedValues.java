package com.kriyven.records;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.DecimalNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.config.FieldValues;
import com.kriyven.config.Formula;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.config.model.BusinessConfig.FieldDef;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Calculates rollup and computed fields at read time. Derived values are never stored, so they can't drift
 * from the records they summarize (e.g. a project's actual cost always equals the sum of its expenses).
 */
@Component
public class DerivedValues {

    private final RecordRepository records;
    private final Map<String, Formula> formulas = new ConcurrentHashMap<>();

    public DerivedValues(RecordRepository records) {
        this.records = records;
    }

    /** Returns copies of each row's data with derived fields filled in, keyed by record id. */
    public Map<UUID, ObjectNode> enrich(UUID businessId, BusinessConfig config, EntityDef entity, List<RecordRow> rows) {
        Map<UUID, ObjectNode> out = new LinkedHashMap<>();
        for (RecordRow row : rows) {
            out.put(row.id(), row.data().deepCopy());
        }
        Map<String, List<RecordRow>> childCache = new HashMap<>();
        for (FieldDef f : entity.fields()) {
            if (!"rollup".equals(f.type())) {
                continue;
            }
            var rollup = f.rollup();
            List<RecordRow> children = childCache.computeIfAbsent(rollup.entity(),
                    key -> records.listByEntity(businessId, key));
            Map<String, BigDecimal> totals = new HashMap<>();
            for (RecordRow child : children) {
                JsonNode ref = child.data().get(rollup.via());
                if (ref == null || !ref.isTextual()) {
                    continue;
                }
                BigDecimal value = "count".equals(rollup.fn()) ? BigDecimal.ONE
                        : FieldValues.decimal(child.data().get(rollup.field()));
                if (value != null) {
                    totals.merge(ref.asText(), value, BigDecimal::add);
                }
            }
            for (var entry : out.entrySet()) {
                BigDecimal total = totals.getOrDefault(entry.getKey().toString(), BigDecimal.ZERO);
                entry.getValue().set(f.key(), DecimalNode.valueOf("count".equals(rollup.fn()) ? total
                        : total.setScale(Math.max(2, total.scale()), RoundingMode.HALF_UP)));
            }
        }
        List<FieldDef> order = computedOrder(entity);
        for (ObjectNode data : out.values()) {
            for (FieldDef f : order) {
                Formula formula = formulas.computeIfAbsent(f.formula(), Formula::parse);
                BigDecimal value = formula.evaluate(name -> FieldValues.decimal(data.get(name)));
                data.set(f.key(), value == null ? NullNode.getInstance()
                        : DecimalNode.valueOf(value.setScale(2, RoundingMode.HALF_UP)));
            }
        }
        return out;
    }

    public ObjectNode enrichOne(UUID businessId, BusinessConfig config, EntityDef entity, RecordRow row) {
        return enrich(businessId, config, entity, List.of(row)).get(row.id());
    }

    /** Topological order so computed fields may depend on other computed fields (cycles are rejected by validation). */
    private static List<FieldDef> computedOrder(EntityDef entity) {
        Map<String, FieldDef> computed = new LinkedHashMap<>();
        for (FieldDef f : entity.fields()) {
            if ("computed".equals(f.type())) {
                computed.put(f.key(), f);
            }
        }
        List<FieldDef> order = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        for (String key : computed.keySet()) {
            visit(key, computed, visited, order);
        }
        return order;
    }

    private static void visit(String key, Map<String, FieldDef> computed, Set<String> visited, List<FieldDef> order) {
        if (!visited.add(key)) {
            return;
        }
        FieldDef f = computed.get(key);
        for (String ref : Formula.parse(f.formula()).references()) {
            if (computed.containsKey(ref)) {
                visit(ref, computed, visited, order);
            }
        }
        order.add(f);
    }
}
