package com.kriyven.analytics;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.business.AccessContext;
import com.kriyven.config.ConfigVisibility;
import com.kriyven.config.FieldValues;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.config.model.BusinessConfig.AggregateDef;
import com.kriyven.config.model.BusinessConfig.DashboardDef;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.config.model.BusinessConfig.ReportDef;
import com.kriyven.config.model.BusinessConfig.WidgetDef;
import com.kriyven.config.model.BusinessConfig.WorkflowDef;
import com.kriyven.inventory.InventoryService;
import com.kriyven.inventory.InventoryService.ItemView;
import com.kriyven.records.Conditions;
import com.kriyven.records.DerivedValues;
import com.kriyven.records.RecordRepository;
import com.kriyven.records.RecordRow;
import com.kriyven.records.RecordService;
import com.kriyven.records.RecordService.RecordView;
import com.kriyven.shared.ApiException;
import com.kriyven.workflow.WorkflowRules;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Configurable dashboards and reports computed from records. Restricted fields respect member permissions. */
@Service
public class AnalyticsService {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Group(String key, String label, BigDecimal value) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record WidgetView(String key, String type, String label, BigDecimal value, List<Group> groups,
                             List<RecordView> records, List<ItemView> items) {
    }

    public record DashboardView(String key, String label, List<WidgetView> widgets) {
    }

    public record Column(String key, String label, String type) {
    }

    public record ReportGroup(String key, String label, int count, Map<String, BigDecimal> aggregates) {
    }

    public record ReportView(String key, String label, List<Column> columns, List<Map<String, Object>> rows,
                             List<ReportGroup> groups, Map<String, BigDecimal> totals, boolean truncated) {
    }

    private static final int MAX_REPORT_ROWS = 1000;

    private final RecordRepository records;
    private final RecordService recordService;
    private final DerivedValues derived;
    private final InventoryService inventory;

    public AnalyticsService(RecordRepository records, RecordService recordService, DerivedValues derived,
                            InventoryService inventory) {
        this.records = records;
        this.recordService = recordService;
        this.derived = derived;
        this.inventory = inventory;
    }

    private record Row(RecordRow row, ObjectNode data) {
    }

    public DashboardView dashboard(AccessContext ctx, String key) {
        BusinessConfig c = ctx.config();
        if (!c.moduleEnabled("dashboards")) {
            throw ApiException.unprocessable("MODULE_DISABLED", "The dashboards module is not enabled");
        }
        DashboardDef d = c.dashboard(key).orElseThrow(() -> ApiException.notFound("Dashboard"));
        Map<String, List<Row>> cache = new HashMap<>();
        List<WidgetView> widgets = new ArrayList<>();
        for (WidgetDef w : d.widgets()) {
            if (!ConfigVisibility.widgetVisible(c, w, ctx.permissions())) {
                continue;
            }
            if ("lowStock".equals(w.type())) {
                widgets.add(new WidgetView(w.key(), w.type(), w.label(), null, null, null, inventory.lowStock(ctx)));
                continue;
            }
            EntityDef e = c.entity(w.entity()).orElseThrow();
            List<Row> rows = cache.computeIfAbsent(e.key(), k -> rows(ctx, e)).stream()
                    .filter(r -> Conditions.all(w.filters(), r.data()))
                    .toList();
            widgets.add(switch (w.type()) {
                case "count" -> new WidgetView(w.key(), w.type(), w.label(), BigDecimal.valueOf(rows.size()), null, null, null);
                case "sum" -> new WidgetView(w.key(), w.type(), w.label(), aggregate("sum", w.field(), rows), null, null, null);
                case "avg" -> new WidgetView(w.key(), w.type(), w.label(), aggregate("avg", w.field(), rows), null, null, null);
                case "groupCount", "groupSum" -> new WidgetView(w.key(), w.type(), w.label(), null,
                        groups(ctx, e, w.groupBy(), "groupSum".equals(w.type()) ? w.field() : null, rows), null, null);
                case "recent" -> new WidgetView(w.key(), w.type(), w.label(), null, null, recordService.views(ctx, e,
                        rows.stream().sorted(Comparator.comparing((Row r) -> r.row().createdAt()).reversed())
                                .limit(w.limit() == null ? 5 : w.limit()).map(Row::row).toList()), null);
                default -> throw new IllegalStateException("Unsupported widget " + w.type());
            });
        }
        return new DashboardView(d.key(), d.label(), widgets);
    }

    public ReportView report(AccessContext ctx, String key) {
        BusinessConfig c = ctx.config();
        if (!c.moduleEnabled("reports")) {
            throw ApiException.unprocessable("MODULE_DISABLED", "The reports module is not enabled");
        }
        ReportDef r = c.report(key).orElseThrow(() -> ApiException.notFound("Report"));
        EntityDef e = ctx.entity(r.entity(), "read");
        boolean restricted = ctx.permissions().canViewRestricted();
        List<String> columns = r.columns().stream().filter(col -> restricted || !ConfigVisibility.isRestricted(e, col)).toList();
        List<AggregateDef> aggregates = r.aggregates().stream()
                .filter(a -> restricted || !ConfigVisibility.isRestricted(e, a.field())).toList();
        List<Row> rows = rows(ctx, e).stream().filter(row -> Conditions.all(r.filters(), row.data())).toList();

        List<Column> columnViews = columns.stream().map(col -> switch (col) {
            case "title" -> new Column(col, e.field(e.titleField()).map(f -> f.label()).orElse("Title"), "text");
            case "stage" -> new Column(col, "Stage", "stage");
            case "createdAt" -> new Column(col, "Created", "datetime");
            case "updatedAt" -> new Column(col, "Updated", "datetime");
            default -> e.field(col).map(f -> new Column(col, f.label(), f.type())).orElse(new Column(col, col, "text"));
        }).toList();

        List<Map<String, Object>> outRows = new ArrayList<>();
        for (Row row : rows.subList(0, Math.min(rows.size(), MAX_REPORT_ROWS))) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", row.row().id());
            for (String col : columns) {
                out.put(col, switch (col) {
                    case "title" -> RecordService.title(c, e, row.data());
                    case "stage" -> row.data().path("stage").asText(null);
                    case "createdAt" -> row.row().createdAt();
                    case "updatedAt" -> row.row().updatedAt();
                    default -> row.data().get(col);
                });
            }
            outRows.add(out);
        }

        List<ReportGroup> groups = new ArrayList<>();
        if (r.groupBy() != null && (restricted || !ConfigVisibility.isRestricted(e, r.groupBy()))) {
            Map<String, List<Row>> byKey = new LinkedHashMap<>();
            for (Row row : rows) {
                byKey.computeIfAbsent(groupKey(row, r.groupBy()), k -> new ArrayList<>()).add(row);
            }
            Map<String, String> labels = labels(ctx, e, r.groupBy(), byKey.keySet());
            byKey.forEach((k, list) -> groups.add(new ReportGroup(k, labels.getOrDefault(k, k), list.size(),
                    aggregates(aggregates, list))));
        }
        return new ReportView(r.key(), r.label(), columnViews, outRows, groups, aggregates(aggregates, rows),
                rows.size() > MAX_REPORT_ROWS);
    }

    // ---------------------------------------------------------------- internals

    private List<Row> rows(AccessContext ctx, EntityDef e) {
        List<RecordRow> list = records.listByEntity(ctx.businessId(), e.key());
        Map<UUID, ObjectNode> enriched = derived.enrich(ctx.businessId(), ctx.config(), e, list);
        List<Row> out = new ArrayList<>(list.size());
        for (RecordRow row : list) {
            ObjectNode data = enriched.get(row.id());
            data.put("stage", WorkflowRules.stage(ctx.config(), e, row.stage(), data));
            out.add(new Row(row, data));
        }
        return out;
    }

    private static Map<String, BigDecimal> aggregates(List<AggregateDef> defs, List<Row> rows) {
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        for (AggregateDef a : defs) {
            String name = a.field() == null ? a.fn() : a.fn() + "_" + a.field();
            out.put(name, aggregate(a.fn(), a.field(), rows));
        }
        return out;
    }

    private static BigDecimal aggregate(String fn, String field, List<Row> rows) {
        if ("count".equals(fn)) {
            return BigDecimal.valueOf(field == null ? rows.size()
                    : rows.stream().filter(r -> !FieldValues.isEmpty(r.data().get(field))).count());
        }
        List<BigDecimal> values = rows.stream().map(r -> FieldValues.decimal(r.data().get(field)))
                .filter(v -> v != null).toList();
        if (values.isEmpty()) {
            return "sum".equals(fn) ? BigDecimal.ZERO.setScale(2) : null;
        }
        return switch (fn) {
            case "sum" -> scale(values.stream().reduce(BigDecimal.ZERO, BigDecimal::add));
            case "avg" -> values.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                    .divide(BigDecimal.valueOf(values.size()), 2, RoundingMode.HALF_UP);
            case "min" -> scale(values.stream().min(Comparator.naturalOrder()).orElseThrow());
            case "max" -> scale(values.stream().max(Comparator.naturalOrder()).orElseThrow());
            default -> null;
        };
    }

    private static BigDecimal scale(BigDecimal v) {
        return v.setScale(Math.max(2, v.scale()), RoundingMode.HALF_UP);
    }

    private List<Group> groups(AccessContext ctx, EntityDef e, String groupBy, String sumField, List<Row> rows) {
        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        WorkflowDef wf = "stage".equals(groupBy) ? ctx.config().workflowOf(e).orElse(null) : null;
        if (wf != null) {
            wf.stages().forEach(s -> totals.put(s.key(), BigDecimal.ZERO));
        }
        for (Row row : rows) {
            BigDecimal add = sumField == null ? BigDecimal.ONE : FieldValues.decimal(row.data().get(sumField));
            totals.merge(groupKey(row, groupBy), add == null ? BigDecimal.ZERO : add, BigDecimal::add);
        }
        Map<String, String> labels = labels(ctx, e, groupBy, totals.keySet());
        List<Group> out = new ArrayList<>();
        totals.forEach((k, v) -> out.add(new Group(k, labels.getOrDefault(k, k), sumField == null ? v : scale(v))));
        if (wf == null) {
            out.sort(Comparator.comparing(Group::value).reversed());
        }
        return out;
    }

    private static String groupKey(Row row, String groupBy) {
        JsonNode v = row.data().get(groupBy);
        return FieldValues.isEmpty(v) ? "" : v.asText();
    }

    private Map<String, String> labels(AccessContext ctx, EntityDef e, String groupBy, Set<String> keys) {
        Map<String, String> out = new HashMap<>();
        out.put("", "(none)");
        if ("stage".equals(groupBy)) {
            ctx.config().workflowOf(e).ifPresent(w -> w.stages().forEach(s -> out.put(s.key(), s.label())));
            return out;
        }
        var field = e.field(groupBy).orElse(null);
        if (field == null) {
            return out;
        }
        switch (field.type()) {
            case "select" -> field.options().forEach(o -> out.put(o.value(), o.label()));
            case "boolean" -> {
                out.put("true", "Yes");
                out.put("false", "No");
            }
            case "reference" -> {
                Set<UUID> ids = new HashSet<>();
                for (String k : keys) {
                    try {
                        ids.add(UUID.fromString(k));
                    } catch (IllegalArgumentException ignored) {
                        // empty group key
                    }
                }
                EntityDef target = ctx.config().entity(field.target()).orElse(null);
                if (target != null) {
                    for (RecordRow ref : records.findAll(ctx.businessId(), ids)) {
                        out.put(ref.id().toString(), RecordService.title(ctx.config(), target, ref.data()));
                    }
                }
            }
            default -> {
            }
        }
        return out;
    }
}
