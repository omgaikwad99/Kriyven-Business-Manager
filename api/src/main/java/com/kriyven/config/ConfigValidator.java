package com.kriyven.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.config.model.BusinessConfig.ActionDef;
import com.kriyven.config.model.BusinessConfig.AggregateDef;
import com.kriyven.config.model.BusinessConfig.AutomationDef;
import com.kriyven.config.model.BusinessConfig.CategoryDef;
import com.kriyven.config.model.BusinessConfig.ConditionDef;
import com.kriyven.config.model.BusinessConfig.DashboardDef;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.config.model.BusinessConfig.FieldDef;
import com.kriyven.config.model.BusinessConfig.OptionDef;
import com.kriyven.config.model.BusinessConfig.ReportDef;
import com.kriyven.config.model.BusinessConfig.RoleDef;
import com.kriyven.config.model.BusinessConfig.StageDef;
import com.kriyven.config.model.BusinessConfig.TransitionDef;
import com.kriyven.config.model.BusinessConfig.UnitDef;
import com.kriyven.config.model.BusinessConfig.WidgetDef;
import com.kriyven.config.model.BusinessConfig.WorkflowDef;
import com.kriyven.shared.FieldIssue;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Validates a {@link BusinessConfig} against the allowlist described in docs/configuration-schema.md.
 * Both human-authored and AI-proposed configurations go through this exact validator.
 */
@Component
public class ConfigValidator {

    public static final Pattern KEY = Pattern.compile("^[a-z][a-zA-Z0-9_]{0,39}$");
    public static final String OWNER = "OWNER";
    public static final String ITEM_TARGET = "@item";
    public static final Set<String> MODULES = Set.of("records", "inventory", "approvals", "automations", "dashboards",
            "reports", "money");
    public static final Set<String> TERMINOLOGY_KEYS = Set.of("item", "items", "stock", "unit", "category", "categories",
            "dashboard", "approvals", "notifications", "reports", "settings", "customer", "customers", "supplier", "suppliers");
    public static final Set<String> FIELD_TYPES = Set.of("text", "longText", "email", "phone", "number", "money", "date",
            "boolean", "select", "multiSelect", "reference", "computed", "rollup");
    public static final Set<String> NUMERIC_TYPES = Set.of("number", "money", "computed", "rollup");
    public static final Set<String> RESERVED_FIELDS = Set.of("id", "stage", "createdAt", "updatedAt", "createdBy");
    public static final Set<String> TITLE_TYPES = Set.of("text", "email", "phone", "select", "date", "number", "money");
    public static final Set<String> GROUPABLE_TYPES = Set.of("text", "select", "boolean", "reference", "date", "email", "phone");
    public static final Set<String> ENTITY_PERMISSIONS = Set.of("read", "create", "update", "delete", "transition");
    public static final Set<String> INVENTORY_PERMISSIONS = Set.of("read", "move", "manage");
    /** read = ledger, balances and invoices; record = add income/expense/payments; invoice = issue/cancel invoices. */
    public static final Set<String> MONEY_PERMISSIONS = Set.of("read", "record", "invoice");
    public static final Set<String> MESSAGE_CHANNELS = Set.of("email", "sms", "whatsapp");
    public static final Set<String> TRIGGERS = Set.of("recordCreated", "recordUpdated", "stageChanged", "stockLow");
    public static final Set<String> OPS = Set.of("eq", "neq", "gt", "gte", "lt", "lte", "empty", "notEmpty", "in");
    public static final Set<String> ACTIONS = Set.of("notify", "setField", "sendMessage");
    public static final Set<String> WIDGETS = Set.of("count", "sum", "avg", "groupCount", "groupSum", "recent", "lowStock");
    public static final Set<String> AGGREGATES = Set.of("sum", "avg", "count", "min", "max");
    public static final Set<String> BUILTIN_COLUMNS = Set.of("title", "stage", "createdAt", "updatedAt");
    public static final Set<String> STOCK_PLACEHOLDERS = Set.of("name", "sku", "balance", "unit");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([a-zA-Z_][a-zA-Z0-9_]*)\\s*}}");
    private static final Pattern COLOR = Pattern.compile("^([a-z]{3,12}|#[0-9a-fA-F]{6})$");

    public ValidationResult validate(BusinessConfig config) {
        Run run = new Run(config);
        run.all();
        return new ValidationResult(List.copyOf(run.errors), List.copyOf(run.warnings));
    }

    private static final class Run {
        private final BusinessConfig c;
        private final List<FieldIssue> errors = new ArrayList<>();
        private final List<String> warnings = new ArrayList<>();
        private final Set<String> roleKeys = new HashSet<>();

        Run(BusinessConfig c) {
            this.c = c;
        }

        void all() {
            if (!Integer.valueOf(1).equals(c.schemaVersion())) {
                err("schemaVersion", "must be 1");
            }
            key("businessType", c.businessType());
            text("businessLabel", c.businessLabel(), 80, false);
            modules();
            terminology();
            units();
            categories();
            for (RoleDef r : c.roles()) {
                if (r != null && r.key() != null) {
                    roleKeys.add(r.key());
                }
            }
            entities();
            workflows();
            roles();
            automations();
            dashboards();
            reports();
            inventory();
            money();
        }

        void money() {
            var m = c.money();
            for (int i = 0; i < m.partyEntities().size(); i++) {
                String key = m.partyEntities().get(i);
                if (c.entity(key).isEmpty()) {
                    err("money.partyEntities[" + i + "]", "unknown entity '" + key + "'");
                }
            }
            if (new HashSet<>(m.partyEntities()).size() != m.partyEntities().size()) {
                err("money.partyEntities", "duplicate entity");
            }
            moneyCategories("money.expenseCategories", m.expenseCategories());
            moneyCategories("money.incomeCategories", m.incomeCategories());
        }

        void moneyCategories(String path, List<CategoryDef> list) {
            if (list.size() > 50) {
                err(path, "at most 50 categories are allowed");
            }
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < list.size(); i++) {
                CategoryDef cat = list.get(i);
                String p = path + "[" + i + "]";
                if (cat == null) {
                    err(p, "must not be null");
                    continue;
                }
                if (key(p + ".code", cat.code()) && !seen.add(cat.code())) {
                    err(p + ".code", "duplicate category");
                }
                text(p + ".label", cat.label(), 60, true);
                if (cat.parent() != null) {
                    err(p + ".parent", "money categories cannot be nested");
                }
            }
        }

        void err(String path, String message) {
            errors.add(new FieldIssue(path, message));
        }

        boolean key(String path, String value) {
            if (value == null || !KEY.matcher(value).matches()) {
                err(path, "must be a key: starts with a lowercase letter, then letters, digits or '_' (max 40)");
                return false;
            }
            return true;
        }

        void text(String path, String value, int max, boolean required) {
            if (value == null || value.isBlank()) {
                if (required) {
                    err(path, "is required");
                }
            } else if (value.length() > max) {
                err(path, "must be at most " + max + " characters");
            }
        }

        boolean roleExists(String role) {
            return OWNER.equals(role) || roleKeys.contains(role);
        }

        boolean viewsRestricted(String role) {
            return OWNER.equals(role) || c.role(role).map(r -> Boolean.TRUE.equals(r.viewRestricted())).orElse(false);
        }

        void modules() {
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < c.modules().size(); i++) {
                String m = c.modules().get(i);
                if (m == null || !MODULES.contains(m)) {
                    err("modules[" + i + "]", "unknown module; allowed: " + MODULES);
                } else if (!seen.add(m)) {
                    err("modules[" + i + "]", "duplicate module");
                }
            }
        }

        void terminology() {
            c.terminology().forEach((k, v) -> {
                if (!TERMINOLOGY_KEYS.contains(k)) {
                    err("terminology." + k, "unknown terminology key; allowed: " + TERMINOLOGY_KEYS);
                }
                text("terminology." + k, v, 60, true);
            });
        }

        void units() {
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < c.units().size(); i++) {
                UnitDef u = c.units().get(i);
                String p = "units[" + i + "]";
                if (u == null) {
                    err(p, "must not be null");
                    continue;
                }
                if (key(p + ".code", u.code()) && !seen.add(u.code())) {
                    err(p + ".code", "duplicate unit code");
                }
                text(p + ".label", u.label(), 40, true);
                if (u.decimals() != null && (u.decimals() < 0 || u.decimals() > 4)) {
                    err(p + ".decimals", "must be between 0 and 4");
                }
            }
            if (c.moduleEnabled("inventory") && c.units().isEmpty()) {
                err("units", "at least one unit is required when the inventory module is enabled");
            }
        }

        void categories() {
            Set<String> seen = new HashSet<>();
            Map<String, String> parents = new HashMap<>();
            for (int i = 0; i < c.categories().size(); i++) {
                CategoryDef cat = c.categories().get(i);
                String p = "categories[" + i + "]";
                if (cat == null) {
                    err(p, "must not be null");
                    continue;
                }
                if (key(p + ".code", cat.code()) && !seen.add(cat.code())) {
                    err(p + ".code", "duplicate category code");
                }
                text(p + ".label", cat.label(), 60, true);
                if (cat.parent() != null) {
                    parents.put(cat.code(), cat.parent());
                }
            }
            for (int i = 0; i < c.categories().size(); i++) {
                CategoryDef cat = c.categories().get(i);
                if (cat == null || cat.parent() == null) {
                    continue;
                }
                if (!seen.contains(cat.parent())) {
                    err("categories[" + i + "].parent", "unknown parent category");
                    continue;
                }
                String cursor = cat.parent();
                for (int hops = 0; cursor != null; hops++) {
                    if (cursor.equals(cat.code()) || hops > c.categories().size()) {
                        err("categories[" + i + "].parent", "category hierarchy contains a cycle");
                        break;
                    }
                    cursor = parents.get(cursor);
                }
            }
        }

        void roles() {
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < c.roles().size(); i++) {
                RoleDef r = c.roles().get(i);
                String p = "roles[" + i + "]";
                if (r == null) {
                    err(p, "must not be null");
                    continue;
                }
                if (key(p + ".key", r.key())) {
                    if (r.key().equalsIgnoreCase(OWNER)) {
                        err(p + ".key", "'owner' is a built-in role");
                    } else if (!seen.add(r.key())) {
                        err(p + ".key", "duplicate role");
                    }
                }
                text(p + ".label", r.label(), 60, true);
                r.permissions().forEach((entity, perms) -> {
                    String pp = p + ".permissions." + entity;
                    if (!"*".equals(entity) && c.entity(entity).isEmpty()) {
                        err(pp, "unknown entity");
                    }
                    if (perms == null) {
                        err(pp, "must be a list");
                        return;
                    }
                    for (String perm : perms) {
                        if (!ENTITY_PERMISSIONS.contains(perm)) {
                            err(pp, "unknown permission '" + perm + "'; allowed: " + ENTITY_PERMISSIONS);
                        }
                    }
                });
                for (String perm : r.inventory()) {
                    if (!INVENTORY_PERMISSIONS.contains(perm)) {
                        err(p + ".inventory", "unknown permission '" + perm + "'; allowed: " + INVENTORY_PERMISSIONS);
                    }
                }
                for (String perm : r.money()) {
                    if (!MONEY_PERMISSIONS.contains(perm)) {
                        err(p + ".money", "unknown permission '" + perm + "'; allowed: " + MONEY_PERMISSIONS);
                    }
                }
            }
        }

        void entities() {
            if (c.entities().size() > 40) {
                err("entities", "at most 40 entities are allowed");
            }
            if (!c.entities().isEmpty() && !c.moduleEnabled("records")) {
                err("modules", "the 'records' module must be enabled when entities are defined");
            }
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < c.entities().size(); i++) {
                EntityDef e = c.entities().get(i);
                String p = "entities[" + i + "]";
                if (e == null) {
                    err(p, "must not be null");
                    continue;
                }
                if (key(p + ".key", e.key()) && !seen.add(e.key())) {
                    err(p + ".key", "duplicate entity");
                }
                text(p + ".label", e.label(), 60, true);
                text(p + ".pluralLabel", e.pluralLabel(), 60, true);
                text(p + ".description", e.description(), 300, false);
                text(p + ".icon", e.icon(), 40, false);
                if (e.fields().isEmpty()) {
                    err(p + ".fields", "at least one field is required");
                } else if (e.fields().size() > 80) {
                    err(p + ".fields", "at most 80 fields are allowed");
                }
                fields(p + ".fields", e.fields(), e);
                var payment = e.payment();
                if (payment != null && (e.field(payment.total()).filter(f -> "money".equals(f.type())).isEmpty()
                        || e.field(payment.received()).filter(f -> "money".equals(f.type())
                            || f.rollup() != null && "sum".equals(f.rollup().fn())).isEmpty()
                        || e.field(payment.balance()).filter(f -> "computed".equals(f.type())).isEmpty())) {
                    err(p + ".payment", "choose a money total, received amount or sum rollup, and computed balance");
                }
                if (e.titleField() == null) {
                    err(p + ".titleField", "is required");
                } else {
                    e.field(e.titleField()).ifPresentOrElse(f -> {
                        if (!TITLE_TYPES.contains(f.type())) {
                            err(p + ".titleField", "must be a text, email, phone, select, date, number or money field");
                        }
                        if (f.restrictedFlag()) {
                            err(p + ".titleField", "cannot be a restricted field");
                        }
                    }, () -> err(p + ".titleField", "unknown field '" + e.titleField() + "'"));
                }
                if (e.workflow() != null && c.workflow(e.workflow()).isEmpty()) {
                    err(p + ".workflow", "unknown workflow '" + e.workflow() + "'");
                }
            }
        }

        void fields(String path, List<FieldDef> fields, EntityDef owner) {
            boolean itemFields = owner == null;
            Set<String> seen = new HashSet<>();
            for (int j = 0; j < fields.size(); j++) {
                FieldDef f = fields.get(j);
                String fp = path + "[" + j + "]";
                if (f == null) {
                    err(fp, "must not be null");
                    continue;
                }
                if (key(fp + ".key", f.key())) {
                    if (RESERVED_FIELDS.contains(f.key())) {
                        err(fp + ".key", "'" + f.key() + "' is reserved");
                    } else if (!seen.add(f.key())) {
                        err(fp + ".key", "duplicate field");
                    }
                }
                text(fp + ".label", f.label(), 60, true);
                text(fp + ".helpText", f.helpText(), 300, false);
                String type = f.type();
                if (type == null || !FIELD_TYPES.contains(type)) {
                    err(fp + ".type", "unknown field type; allowed: " + FIELD_TYPES);
                    continue;
                }
                if (itemFields && Set.of("reference", "computed", "rollup").contains(type)) {
                    err(fp + ".type", "'" + type + "' is not supported for item fields");
                    continue;
                }
                boolean numeric = type.equals("number") || type.equals("money");
                boolean textual = type.equals("text") || type.equals("longText");
                if (f.maxLength() != null) {
                    if (!textual) {
                        err(fp + ".maxLength", "only applies to text fields");
                    } else if (f.maxLength() < 1 || f.maxLength() > 5000) {
                        err(fp + ".maxLength", "must be between 1 and 5000");
                    }
                }
                if ((f.min() != null || f.max() != null) && !numeric) {
                    err(fp, "min/max only apply to number and money fields");
                }
                if (f.min() != null && f.max() != null && f.min().compareTo(f.max()) > 0) {
                    err(fp + ".min", "must not be greater than max");
                }
                if (f.unit() != null) {
                    if (!type.equals("number")) {
                        err(fp + ".unit", "only applies to number fields");
                    } else if (c.unit(f.unit()).isEmpty()) {
                        err(fp + ".unit", "unknown unit '" + f.unit() + "'");
                    }
                }
                options(fp, f, type.equals("select") || type.equals("multiSelect"));
                if (type.equals("reference")) {
                    if (f.target() == null) {
                        err(fp + ".target", "is required for reference fields");
                    } else if (ITEM_TARGET.equals(f.target())) {
                        if (!c.moduleEnabled("inventory")) {
                            err(fp + ".target", "'@item' references require the 'inventory' module");
                        }
                    } else if (c.entity(f.target()).isEmpty()) {
                        err(fp + ".target", "unknown entity '" + f.target() + "'");
                    }
                } else if (f.target() != null) {
                    err(fp + ".target", "only applies to reference fields");
                }
                if (type.equals("computed")) {
                    formula(fp, f, owner);
                } else if (f.formula() != null) {
                    err(fp + ".formula", "only applies to computed fields");
                }
                if (type.equals("rollup")) {
                    rollup(fp, f, owner);
                } else if (f.rollup() != null) {
                    err(fp + ".rollup", "only applies to rollup fields");
                }
                if (f.requiredFlag() && f.derived()) {
                    err(fp + ".required", "calculated fields cannot be required");
                }
                if (f.requiredFlag() && f.restrictedFlag()) {
                    err(fp + ".required", "restricted fields cannot be required (some roles cannot fill them)");
                }
                JsonNode dv = f.defaultValue();
                if (dv != null && !dv.isNull()) {
                    if (f.derived() || type.equals("reference")) {
                        err(fp + ".defaultValue", "is not supported for this field type");
                    } else {
                        FieldValues.Checked checked = FieldValues.check(f, dv);
                        if (checked.failed()) {
                            err(fp + ".defaultValue", checked.error());
                        }
                    }
                }
            }
            if (owner != null) {
                computedCycles(path, owner);
            }
        }

        void options(String fp, FieldDef f, boolean expected) {
            List<OptionDef> options = f.options();
            if (!expected) {
                if (options != null && !options.isEmpty()) {
                    err(fp + ".options", "only apply to select fields");
                }
                return;
            }
            if (options == null || options.isEmpty() || options.size() > 100) {
                err(fp + ".options", "select fields need 1 to 100 options");
                return;
            }
            Set<String> values = new HashSet<>();
            for (int k = 0; k < options.size(); k++) {
                OptionDef o = options.get(k);
                String op = fp + ".options[" + k + "]";
                if (o == null) {
                    err(op, "must not be null");
                    continue;
                }
                text(op + ".value", o.value(), 60, true);
                text(op + ".label", o.label(), 60, true);
                if (o.value() != null && !values.add(o.value())) {
                    err(op + ".value", "duplicate option");
                }
            }
        }

        void formula(String fp, FieldDef f, EntityDef owner) {
            if (f.formula() == null) {
                err(fp + ".formula", "is required for computed fields");
                return;
            }
            try {
                Formula formula = Formula.parse(f.formula());
                for (String ref : formula.references()) {
                    var target = owner.field(ref);
                    if (target.isEmpty()) {
                        err(fp + ".formula", "unknown field '" + ref + "'");
                    } else if (!NUMERIC_TYPES.contains(target.get().type())) {
                        err(fp + ".formula", "field '" + ref + "' is not numeric");
                    } else if (target.get().restrictedFlag() && !f.restrictedFlag()) {
                        err(fp + ".restricted", "must be true because the formula uses restricted field '" + ref + "'");
                    }
                }
            } catch (Formula.FormulaException e) {
                err(fp + ".formula", e.getMessage());
            }
        }

        void rollup(String fp, FieldDef f, EntityDef owner) {
            var r = f.rollup();
            if (r == null) {
                err(fp + ".rollup", "is required for rollup fields");
                return;
            }
            var child = c.entity(r.entity());
            if (child.isEmpty()) {
                err(fp + ".rollup.entity", "unknown entity '" + r.entity() + "'");
                return;
            }
            var via = child.get().field(r.via());
            if (via.isEmpty() || !"reference".equals(via.get().type()) || !owner.key().equals(via.get().target())) {
                err(fp + ".rollup.via", "must be a reference field in '" + r.entity() + "' that targets '" + owner.key() + "'");
            }
            if (!"sum".equals(r.fn()) && !"count".equals(r.fn())) {
                err(fp + ".rollup.fn", "must be 'sum' or 'count'");
            } else if ("sum".equals(r.fn())) {
                var source = child.get().field(r.field());
                if (source.isEmpty() || !Set.of("number", "money").contains(source.get().type())) {
                    err(fp + ".rollup.field", "must be a number or money field of '" + r.entity() + "'");
                } else if (source.get().restrictedFlag() && !f.restrictedFlag()) {
                    err(fp + ".restricted", "must be true because the rollup uses a restricted field");
                }
            }
        }

        void computedCycles(String path, EntityDef owner) {
            Map<String, Set<String>> graph = new HashMap<>();
            for (FieldDef f : owner.fields()) {
                if (f != null && "computed".equals(f.type()) && f.formula() != null) {
                    try {
                        Set<String> deps = new HashSet<>();
                        for (String ref : Formula.parse(f.formula()).references()) {
                            owner.field(ref).filter(t -> "computed".equals(t.type())).ifPresent(t -> deps.add(ref));
                        }
                        graph.put(f.key(), deps);
                    } catch (Formula.FormulaException ignored) {
                        // reported by formula()
                    }
                }
            }
            Set<String> done = new HashSet<>();
            for (String start : graph.keySet()) {
                if (cycleFrom(start, graph, new HashSet<>(), done)) {
                    err(path, "computed fields form a cycle involving '" + start + "'");
                    return;
                }
            }
        }

        boolean cycleFrom(String node, Map<String, Set<String>> graph, Set<String> stack, Set<String> done) {
            if (done.contains(node)) {
                return false;
            }
            if (!stack.add(node)) {
                return true;
            }
            for (String next : graph.getOrDefault(node, Set.of())) {
                if (cycleFrom(next, graph, stack, done)) {
                    return true;
                }
            }
            stack.remove(node);
            done.add(node);
            return false;
        }

        void workflows() {
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < c.workflows().size(); i++) {
                WorkflowDef w = c.workflows().get(i);
                String p = "workflows[" + i + "]";
                if (w == null) {
                    err(p, "must not be null");
                    continue;
                }
                if (key(p + ".key", w.key()) && !seen.add(w.key())) {
                    err(p + ".key", "duplicate workflow");
                }
                text(p + ".label", w.label(), 60, true);
                if (w.stages().isEmpty() || w.stages().size() > 30) {
                    err(p + ".stages", "a workflow needs 1 to 30 stages");
                }
                Set<String> stages = new HashSet<>();
                for (int j = 0; j < w.stages().size(); j++) {
                    StageDef s = w.stages().get(j);
                    String sp = p + ".stages[" + j + "]";
                    if (s == null) {
                        err(sp, "must not be null");
                        continue;
                    }
                    if (key(sp + ".key", s.key()) && !stages.add(s.key())) {
                        err(sp + ".key", "duplicate stage");
                    }
                    text(sp + ".label", s.label(), 60, true);
                    if (s.action() != null && !Set.of("deliver", "settle", "none").contains(s.action())) {
                        err(sp + ".action", "must be deliver, settle or none");
                    }
                    if (s.color() != null && !COLOR.matcher(s.color()).matches()) {
                        err(sp + ".color", "must be a color name or #RRGGBB");
                    }
                }
                if (w.initialStage() == null || !stages.contains(w.initialStage())) {
                    err(p + ".initialStage", "must be one of the workflow's stages");
                }
                if (w.transitions().size() > 200) {
                    err(p + ".transitions", "at most 200 transitions are allowed");
                }
                Set<String> pairs = new HashSet<>();
                for (int j = 0; j < w.transitions().size(); j++) {
                    TransitionDef t = w.transitions().get(j);
                    String tp = p + ".transitions[" + j + "]";
                    if (t == null) {
                        err(tp, "must not be null");
                        continue;
                    }
                    if (!stages.contains(t.from())) {
                        err(tp + ".from", "unknown stage '" + t.from() + "'");
                    }
                    if (!stages.contains(t.to())) {
                        err(tp + ".to", "unknown stage '" + t.to() + "'");
                    }
                    if (t.from() != null && t.from().equals(t.to())) {
                        err(tp, "a transition must change the stage");
                    }
                    if (!pairs.add(t.from() + "->" + t.to())) {
                        err(tp, "duplicate transition");
                    }
                    text(tp + ".label", t.label(), 60, false);
                    for (String role : t.roles()) {
                        if (!roleExists(role)) {
                            err(tp + ".roles", "unknown role '" + role + "'");
                        }
                    }
                    for (String rf : t.requiredFields()) {
                        key(tp + ".requiredFields", rf);
                    }
                    if (t.approval() != null) {
                        if (!c.moduleEnabled("approvals")) {
                            err(tp + ".approval", "the 'approvals' module must be enabled");
                        }
                        if (t.approval().approverRoles().isEmpty()) {
                            err(tp + ".approval.approverRoles", "at least one approver role is required");
                        }
                        for (String role : t.approval().approverRoles()) {
                            if (!roleExists(role)) {
                                err(tp + ".approval.approverRoles", "unknown role '" + role + "'");
                            }
                        }
                    }
                }
            }
            for (int i = 0; i < c.entities().size(); i++) {
                EntityDef e = c.entities().get(i);
                if (e == null || e.workflow() == null) {
                    continue;
                }
                c.workflow(e.workflow()).ifPresent(w -> {
                    for (TransitionDef t : w.transitions()) {
                        if (t == null) {
                            continue;
                        }
                        for (String rf : t.requiredFields()) {
                            if (e.field(rf).isEmpty()) {
                                errors.add(new FieldIssue("entities[" + c.entities().indexOf(e) + "].workflow",
                                        "transition " + t.from() + " -> " + t.to() + " requires unknown field '" + rf + "'"));
                            }
                        }
                    }
                });
            }
        }

        void automations() {
            if (c.automations().size() > 50) {
                err("automations", "at most 50 automations are allowed");
            }
            if (!c.automations().isEmpty() && !c.moduleEnabled("automations")) {
                warnings.add("Automations are defined but the 'automations' module is disabled; they will not run");
            }
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < c.automations().size(); i++) {
                AutomationDef a = c.automations().get(i);
                String p = "automations[" + i + "]";
                if (a == null) {
                    err(p, "must not be null");
                    continue;
                }
                if (key(p + ".key", a.key()) && !seen.add(a.key())) {
                    err(p + ".key", "duplicate automation");
                }
                text(p + ".label", a.label(), 120, true);
                var trigger = a.trigger();
                if (trigger == null || trigger.type() == null || !TRIGGERS.contains(trigger.type())) {
                    err(p + ".trigger.type", "unknown trigger; allowed: " + TRIGGERS);
                    continue;
                }
                boolean stockLow = trigger.type().equals("stockLow");
                EntityDef entity = null;
                if (stockLow) {
                    if (trigger.entity() != null || trigger.toStage() != null) {
                        err(p + ".trigger", "stockLow triggers do not take an entity or stage");
                    }
                    if (!c.moduleEnabled("inventory")) {
                        err(p + ".trigger", "stockLow requires the 'inventory' module");
                    }
                    if (!a.conditions().isEmpty()) {
                        err(p + ".conditions", "stockLow automations do not support conditions");
                    }
                } else {
                    entity = c.entity(trigger.entity()).orElse(null);
                    if (entity == null) {
                        err(p + ".trigger.entity", "unknown entity '" + trigger.entity() + "'");
                        continue;
                    }
                    if (trigger.toStage() != null) {
                        var wf = c.workflowOf(entity);
                        if (!trigger.type().equals("stageChanged")) {
                            err(p + ".trigger.toStage", "only applies to stageChanged triggers");
                        } else if (wf.isEmpty() || wf.get().stage(trigger.toStage()).isEmpty()) {
                            err(p + ".trigger.toStage", "unknown stage '" + trigger.toStage() + "'");
                        }
                    }
                    for (int j = 0; j < a.conditions().size(); j++) {
                        condition(p + ".conditions[" + j + "]", entity, a.conditions().get(j));
                    }
                }
                if (a.actions().isEmpty() || a.actions().size() > 10) {
                    err(p + ".actions", "an automation needs 1 to 10 actions");
                }
                for (int j = 0; j < a.actions().size(); j++) {
                    action(p + ".actions[" + j + "]", entity, stockLow, a.actions().get(j));
                }
            }
        }

        void action(String p, EntityDef entity, boolean stockLow, ActionDef action) {
            if (action == null || action.type() == null || !ACTIONS.contains(action.type())) {
                err(p + ".type", "unknown action; allowed: " + ACTIONS);
                return;
            }
            switch (action.type()) {
                case "notify" -> notifyAction(p, entity, stockLow, action);
                case "sendMessage" -> sendMessageAction(p, entity, stockLow, action);
                default -> setFieldAction(p, entity, stockLow, action);
            }
        }

        void notifyAction(String p, EntityDef entity, boolean stockLow, ActionDef action) {
            if (action.roles().isEmpty()) {
                err(p + ".roles", "at least one role is required");
            }
            for (String role : action.roles()) {
                if (!roleExists(role)) {
                    err(p + ".roles", "unknown role '" + role + "'");
                }
            }
            for (String channel : action.channels()) {
                if (!MESSAGE_CHANNELS.contains(channel)) {
                    err(p + ".channels", "unknown channel '" + channel + "'; allowed: " + MESSAGE_CHANNELS);
                }
            }
            if (action.channel() != null || action.to() != null) {
                err(p, "'channel' and 'to' only apply to sendMessage actions");
            }
            messageTemplate(p, entity, stockLow, action.message(), r -> action.roles().stream().allMatch(this::viewsRestricted));
        }

        /** Messages people outside the business (e.g. a customer) on a phone/email field of the record. */
        void sendMessageAction(String p, EntityDef entity, boolean stockLow, ActionDef action) {
            if (stockLow) {
                err(p + ".type", "sendMessage is not available for stockLow automations");
                return;
            }
            boolean validChannel = action.channel() != null && MESSAGE_CHANNELS.contains(action.channel());
            if (!validChannel) {
                err(p + ".channel", "must be one of " + MESSAGE_CHANNELS);
            }
            if (!action.roles().isEmpty() || !action.channels().isEmpty()) {
                err(p, "'roles' and 'channels' only apply to notify actions");
            }
            FieldDef target = resolveContactField(entity, action.to());
            if (target == null) {
                err(p + ".to", "must be a phone or email field of '" + entity.key()
                        + "' or of a record it references (e.g. 'customer.phone')");
            } else if (validChannel && !(action.channel().equals("email") ? "email" : "phone").equals(target.type())) {
                err(p + ".to", "must be a " + (action.channel().equals("email") ? "email" : "phone")
                        + " field for channel '" + action.channel() + "'");
            } else if (target.restrictedFlag()) {
                err(p + ".to", "cannot message a restricted field");
            }
            // Messages leave the business: restricted values may never be included.
            messageTemplate(p, entity, false, action.message(), r -> false);
        }

        FieldDef resolveContactField(EntityDef entity, String to) {
            if (to == null || to.isBlank()) {
                return null;
            }
            String[] parts = to.split("\\.");
            if (parts.length == 1) {
                return entity.field(parts[0]).orElse(null);
            }
            if (parts.length != 2) {
                return null;
            }
            var ref = entity.field(parts[0]).orElse(null);
            if (ref == null || !"reference".equals(ref.type()) || ITEM_TARGET.equals(ref.target())) {
                return null;
            }
            return c.entity(ref.target()).flatMap(t -> t.field(parts[1])).orElse(null);
        }

        void messageTemplate(String p, EntityDef entity, boolean stockLow, String message,
                             java.util.function.Predicate<String> restrictedAllowed) {
            text(p + ".message", message, 300, true);
            if (message == null) {
                return;
            }
            Matcher m = PLACEHOLDER.matcher(message);
            while (m.find()) {
                String ph = m.group(1);
                if (stockLow) {
                    if (!STOCK_PLACEHOLDERS.contains(ph)) {
                        err(p + ".message", "unknown placeholder '" + ph + "'; allowed: " + STOCK_PLACEHOLDERS);
                    }
                } else if (!ph.equals("title") && !ph.equals("stage")) {
                    var f = entity.field(ph);
                    if (f.isEmpty()) {
                        err(p + ".message", "unknown placeholder '" + ph + "'");
                    } else if (f.get().restrictedFlag() && !restrictedAllowed.test(ph)) {
                        err(p + ".message", "placeholder '" + ph + "' would reveal a restricted field to people without access");
                    }
                }
            }
        }

        void setFieldAction(String p, EntityDef entity, boolean stockLow, ActionDef action) {
            if (stockLow) {
                err(p + ".type", "setField is not available for stockLow automations");
                return;
            }
            var f = entity.field(action.field());
            if (f.isEmpty()) {
                err(p + ".field", "unknown field '" + action.field() + "'");
                return;
            }
            if (f.get().derived() || "reference".equals(f.get().type())) {
                err(p + ".field", "cannot set calculated or reference fields");
                return;
            }
            FieldValues.Checked checked = FieldValues.check(f.get(), action.value());
            if (checked.failed()) {
                err(p + ".value", checked.error());
            }
        }

        void condition(String p, EntityDef entity, ConditionDef cond) {
            if (cond == null) {
                err(p, "must not be null");
                return;
            }
            String type;
            if ("stage".equals(cond.field())) {
                if (c.workflowOf(entity).isEmpty()) {
                    err(p + ".field", "entity '" + entity.key() + "' has no workflow");
                }
                type = "text";
            } else {
                var f = entity.field(cond.field());
                if (f.isEmpty()) {
                    err(p + ".field", "unknown field '" + cond.field() + "'");
                    return;
                }
                type = f.get().type();
            }
            if (cond.op() == null || !OPS.contains(cond.op())) {
                err(p + ".op", "unknown operator; allowed: " + OPS);
                return;
            }
            boolean hasValue = cond.value() != null && !cond.value().isNull();
            switch (cond.op()) {
                case "empty", "notEmpty" -> {
                    if (hasValue) {
                        err(p + ".value", "must be omitted for '" + cond.op() + "'");
                    }
                }
                case "in" -> {
                    if (!hasValue || !cond.value().isArray() || cond.value().isEmpty()) {
                        err(p + ".value", "must be a non-empty list");
                    }
                }
                case "gt", "gte", "lt", "lte" -> {
                    if (!NUMERIC_TYPES.contains(type) && !"date".equals(type)) {
                        err(p + ".op", "'" + cond.op() + "' only applies to numeric or date fields");
                    }
                    if (!hasValue) {
                        err(p + ".value", "is required");
                    }
                }
                default -> {
                    if (!hasValue) {
                        err(p + ".value", "is required");
                    }
                }
            }
        }

        void groupBy(String p, EntityDef e, String groupBy) {
            if ("stage".equals(groupBy)) {
                if (c.workflowOf(e).isEmpty()) {
                    err(p, "entity '" + e.key() + "' has no workflow");
                }
                return;
            }
            var f = e.field(groupBy);
            if (f.isEmpty() || !GROUPABLE_TYPES.contains(f.get().type())) {
                err(p, "must be 'stage' or a text, select, boolean, reference or date field");
            }
        }

        void numericField(String p, EntityDef e, String field) {
            var f = e.field(field);
            if (f.isEmpty() || !NUMERIC_TYPES.contains(f.get().type())) {
                err(p, "must be a numeric field of '" + e.key() + "'");
            }
        }

        void dashboards() {
            if (!c.dashboards().isEmpty() && !c.moduleEnabled("dashboards")) {
                warnings.add("Dashboards are defined but the 'dashboards' module is disabled");
            }
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < c.dashboards().size(); i++) {
                DashboardDef d = c.dashboards().get(i);
                String p = "dashboards[" + i + "]";
                if (d == null) {
                    err(p, "must not be null");
                    continue;
                }
                if (key(p + ".key", d.key()) && !seen.add(d.key())) {
                    err(p + ".key", "duplicate dashboard");
                }
                text(p + ".label", d.label(), 60, true);
                if (d.widgets().size() > 24) {
                    err(p + ".widgets", "at most 24 widgets are allowed");
                }
                Set<String> widgetKeys = new HashSet<>();
                for (int j = 0; j < d.widgets().size(); j++) {
                    WidgetDef w = d.widgets().get(j);
                    String wp = p + ".widgets[" + j + "]";
                    if (w == null) {
                        err(wp, "must not be null");
                        continue;
                    }
                    if (key(wp + ".key", w.key()) && !widgetKeys.add(w.key())) {
                        err(wp + ".key", "duplicate widget");
                    }
                    text(wp + ".label", w.label(), 80, true);
                    if (w.type() == null || !WIDGETS.contains(w.type())) {
                        err(wp + ".type", "unknown widget type; allowed: " + WIDGETS);
                        continue;
                    }
                    if (w.type().equals("lowStock")) {
                        if (w.entity() != null) {
                            err(wp + ".entity", "lowStock widgets do not take an entity");
                        }
                        if (!c.moduleEnabled("inventory")) {
                            err(wp + ".type", "lowStock requires the 'inventory' module");
                        }
                        continue;
                    }
                    var e = c.entity(w.entity());
                    if (e.isEmpty()) {
                        err(wp + ".entity", "unknown entity '" + w.entity() + "'");
                        continue;
                    }
                    for (int k = 0; k < w.filters().size(); k++) {
                        condition(wp + ".filters[" + k + "]", e.get(), w.filters().get(k));
                    }
                    if (Set.of("sum", "avg", "groupSum").contains(w.type())) {
                        numericField(wp + ".field", e.get(), w.field());
                    }
                    if (Set.of("groupCount", "groupSum").contains(w.type())) {
                        groupBy(wp + ".groupBy", e.get(), w.groupBy());
                    }
                    if (w.limit() != null && (w.limit() < 1 || w.limit() > 50)) {
                        err(wp + ".limit", "must be between 1 and 50");
                    }
                }
            }
        }

        void reports() {
            if (!c.reports().isEmpty() && !c.moduleEnabled("reports")) {
                warnings.add("Reports are defined but the 'reports' module is disabled");
            }
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < c.reports().size(); i++) {
                ReportDef r = c.reports().get(i);
                String p = "reports[" + i + "]";
                if (r == null) {
                    err(p, "must not be null");
                    continue;
                }
                if (key(p + ".key", r.key()) && !seen.add(r.key())) {
                    err(p + ".key", "duplicate report");
                }
                text(p + ".label", r.label(), 60, true);
                var e = c.entity(r.entity());
                if (e.isEmpty()) {
                    err(p + ".entity", "unknown entity '" + r.entity() + "'");
                    continue;
                }
                if (r.columns().isEmpty() || r.columns().size() > 30) {
                    err(p + ".columns", "a report needs 1 to 30 columns");
                }
                for (String col : r.columns()) {
                    if (!BUILTIN_COLUMNS.contains(col) && e.get().field(col).isEmpty()) {
                        err(p + ".columns", "unknown column '" + col + "'");
                    }
                }
                for (int k = 0; k < r.filters().size(); k++) {
                    condition(p + ".filters[" + k + "]", e.get(), r.filters().get(k));
                }
                if (r.groupBy() != null) {
                    groupBy(p + ".groupBy", e.get(), r.groupBy());
                }
                if (r.aggregates().size() > 10) {
                    err(p + ".aggregates", "at most 10 aggregates are allowed");
                }
                for (int k = 0; k < r.aggregates().size(); k++) {
                    AggregateDef a = r.aggregates().get(k);
                    String ap = p + ".aggregates[" + k + "]";
                    if (a == null || a.fn() == null || !AGGREGATES.contains(a.fn())) {
                        err(ap + ".fn", "unknown aggregate; allowed: " + AGGREGATES);
                        continue;
                    }
                    if (!a.fn().equals("count")) {
                        numericField(ap + ".field", e.get(), a.field());
                    }
                }
            }
        }

        void inventory() {
            var inv = c.inventory();
            if (inv.itemFields().size() > 40) {
                err("inventory.itemFields", "at most 40 item fields are allowed");
            }
            fields("inventory.itemFields", inv.itemFields(), null);
            for (FieldDef f : inv.itemFields()) {
                if (f != null && Set.of("sku", "name", "unit", "category", "balance", "lowStockThreshold").contains(f.key())) {
                    err("inventory.itemFields", "'" + f.key() + "' is a built-in item property");
                }
            }
        }
    }
}
