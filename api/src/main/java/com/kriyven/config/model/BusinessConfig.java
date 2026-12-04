package com.kriyven.config.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Versioned, per-business configuration. This is pure data: every industry (and "Other business") is
 * described by an instance of this record, validated by {@code ConfigValidator} against an allowlist.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BusinessConfig(
        Integer schemaVersion,
        String businessType,
        String businessLabel,
        List<String> modules,
        Map<String, String> terminology,
        List<UnitDef> units,
        List<CategoryDef> categories,
        List<RoleDef> roles,
        List<EntityDef> entities,
        List<WorkflowDef> workflows,
        List<AutomationDef> automations,
        List<DashboardDef> dashboards,
        List<ReportDef> reports,
        InventoryDef inventory,
        MoneyDef money) {

    public BusinessConfig {
        modules = orEmpty(modules);
        terminology = terminology == null ? Map.of() : terminology;
        units = orEmpty(units);
        categories = orEmpty(categories);
        roles = orEmpty(roles);
        entities = installmentBalances(orEmpty(entities));
        workflows = orEmpty(workflows);
        automations = orEmpty(automations);
        dashboards = orEmpty(dashboards);
        reports = orEmpty(reports);
        inventory = inventory == null ? new InventoryDef(null, null) : inventory;
        money = money == null ? new MoneyDef(null, null, null) : money;
    }

    // Older milestone configurations stored installments as child records without summing them on the milestone.
    private static List<EntityDef> installmentBalances(List<EntityDef> entities) {
        return entities.stream().map(e -> {
            if (e == null || e.key() == null || e.payment() != null
                    || e.field("installmentDue").filter(f -> "money".equals(f.type())).isEmpty()
                    || e.field("received").isPresent() || e.field("balanceDue").isPresent()) return e;
            RollupDef receipts = null;
            boolean restricted = e.field("installmentDue").orElseThrow().restrictedFlag();
            for (var child : entities) {
                if (child == null || child.field("receivedOn").filter(f -> "date".equals(f.type())).isEmpty()
                        || child.field("amount").filter(f -> "money".equals(f.type())).isEmpty()) continue;
                for (var field : child.fields()) {
                    if (field == null || !"reference".equals(field.type()) || !e.key().equals(field.target())) continue;
                    if (receipts != null) return e; // An ambiguous link needs an explicit configuration.
                    receipts = new RollupDef(child.key(), field.key(), "amount", "sum");
                    restricted |= field.restrictedFlag() || child.field("amount").orElseThrow().restrictedFlag();
                }
            }
            if (receipts == null) return e;
            var fields = new java.util.ArrayList<>(e.fields());
            fields.add(new FieldDef("received", "Payments received", "rollup", null, null, restricted, null, null, null,
                    null, null, null, null, null, null, receipts));
            fields.add(new FieldDef("balanceDue", "Balance due", "computed", null, null, restricted, null, null, null,
                    null, null, null, null, null, "installmentDue - received", null));
            return new EntityDef(e.key(), e.label(), e.pluralLabel(), e.description(), e.icon(), e.titleField(),
                    e.workflow(), fields, e.payment());
        }).toList();
    }

    static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }

    public boolean moduleEnabled(String module) {
        return modules.contains(module);
    }

    public Optional<EntityDef> entity(String key) {
        return entities.stream().filter(e -> e != null && key != null && key.equals(e.key())).findFirst();
    }

    public Optional<WorkflowDef> workflow(String key) {
        return workflows.stream().filter(w -> w != null && key != null && key.equals(w.key())).findFirst();
    }

    public Optional<RoleDef> role(String key) {
        return roles.stream().filter(r -> r != null && key != null && key.equals(r.key())).findFirst();
    }

    public Optional<UnitDef> unit(String code) {
        return units.stream().filter(u -> u != null && code != null && code.equals(u.code())).findFirst();
    }

    public Optional<CategoryDef> category(String code) {
        return categories.stream().filter(c -> c != null && code != null && code.equals(c.code())).findFirst();
    }

    public Optional<DashboardDef> dashboard(String key) {
        return dashboards.stream().filter(d -> d != null && key != null && key.equals(d.key())).findFirst();
    }

    public Optional<ReportDef> report(String key) {
        return reports.stream().filter(r -> r != null && key != null && key.equals(r.key())).findFirst();
    }

    public Optional<WorkflowDef> workflowOf(EntityDef entity) {
        return entity.workflow() == null ? Optional.empty() : workflow(entity.workflow());
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UnitDef(String code, String label, Integer decimals) {
        public int decimalPlaces() {
            return decimals == null ? 2 : decimals;
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CategoryDef(String code, String label, String parent) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RoleDef(String key, String label, Map<String, List<String>> permissions, List<String> inventory,
                          List<String> money, Boolean viewRestricted) {
        public RoleDef {
            permissions = permissions == null ? Map.of() : permissions;
            inventory = orEmpty(inventory);
            money = orEmpty(money);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EntityDef(String key, String label, String pluralLabel, String description, String icon,
                            String titleField, String workflow, List<FieldDef> fields, PaymentDef payment) {
        public EntityDef {
            fields = orEmpty(fields);
        }

        public Optional<FieldDef> field(String fieldKey) {
            return fields.stream().filter(f -> f != null && fieldKey != null && fieldKey.equals(f.key())).findFirst();
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FieldDef(String key, String label, String type, Boolean required, String helpText,
                           Boolean restricted, Boolean showInList, JsonNode defaultValue, Integer maxLength,
                           BigDecimal min, BigDecimal max, String unit, List<OptionDef> options, String target,
                           String formula, RollupDef rollup) {
        public boolean requiredFlag() {
            return Boolean.TRUE.equals(required);
        }

        public boolean restrictedFlag() {
            return Boolean.TRUE.equals(restricted);
        }

        public boolean derived() {
            return "computed".equals(type) || "rollup".equals(type);
        }

        public Optional<OptionDef> option(String value) {
            return options == null ? Optional.empty()
                    : options.stream().filter(o -> o != null && o.value() != null && o.value().equals(value)).findFirst();
        }
    }

    public record OptionDef(String value, String label) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PaymentDef(String total, String received, String balance, boolean outgoing) {}

    public record RollupDef(String entity, String via, String field, String fn) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record WorkflowDef(String key, String label, String initialStage, List<StageDef> stages,
                              List<TransitionDef> transitions) {
        public WorkflowDef {
            stages = orEmpty(stages);
            transitions = orEmpty(transitions);
        }

        public Optional<StageDef> stage(String stageKey) {
            return stages.stream().filter(s -> s != null && stageKey != null && stageKey.equals(s.key())).findFirst();
        }

        public Optional<TransitionDef> transition(String from, String to) {
            return transitions.stream()
                    .filter(t -> t != null && t.from() != null && t.from().equals(from) && t.to() != null && t.to().equals(to))
                    .findFirst();
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record StageDef(String key, String label, Boolean terminal, String color, String action) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TransitionDef(String from, String to, String label, List<String> roles, List<String> requiredFields,
                                ApprovalDef approval) {
        public TransitionDef {
            roles = orEmpty(roles);
            requiredFields = orEmpty(requiredFields);
        }
    }

    public record ApprovalDef(List<String> approverRoles) {
        public ApprovalDef {
            approverRoles = orEmpty(approverRoles);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AutomationDef(String key, String label, Boolean enabled, TriggerDef trigger,
                                List<ConditionDef> conditions, List<ActionDef> actions) {
        public AutomationDef {
            conditions = orEmpty(conditions);
            actions = orEmpty(actions);
        }

        public boolean active() {
            return !Boolean.FALSE.equals(enabled);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TriggerDef(String type, String entity, String toStage) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ConditionDef(String field, String op, JsonNode value) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ActionDef(String type, List<String> roles, String message, String field, JsonNode value,
                            List<String> channels, String channel, String to) {
        public ActionDef {
            roles = orEmpty(roles);
            channels = orEmpty(channels);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DashboardDef(String key, String label, List<WidgetDef> widgets) {
        public DashboardDef {
            widgets = orEmpty(widgets);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record WidgetDef(String key, String type, String label, String entity, String field, String groupBy,
                            List<ConditionDef> filters, Integer limit) {
        public WidgetDef {
            filters = orEmpty(filters);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ReportDef(String key, String label, String entity, List<String> columns, List<ConditionDef> filters,
                            String groupBy, List<AggregateDef> aggregates) {
        public ReportDef {
            columns = orEmpty(columns);
            filters = orEmpty(filters);
            aggregates = orEmpty(aggregates);
        }
    }

    public record AggregateDef(String field, String fn) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record InventoryDef(Boolean allowNegativeStock, List<FieldDef> itemFields) {
        public InventoryDef {
            itemFields = orEmpty(itemFields);
        }

        public boolean negativeStockAllowed() {
            return Boolean.TRUE.equals(allowNegativeStock);
        }

        public Optional<FieldDef> itemField(String key) {
            return itemFields.stream().filter(f -> f != null && key != null && key.equals(f.key())).findFirst();
        }
    }

    /**
     * Money module settings. {@code partyEntities} lists the entities whose records can be customers/suppliers
     * in the ledger (e.g. "customer", "supplier"); categories classify income and expenses.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MoneyDef(List<String> partyEntities, List<CategoryDef> expenseCategories,
                           List<CategoryDef> incomeCategories) {
        public MoneyDef {
            partyEntities = orEmpty(partyEntities);
            expenseCategories = orEmpty(expenseCategories);
            incomeCategories = orEmpty(incomeCategories);
        }
    }
}
