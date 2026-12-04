package com.kriyven.config;

import com.kriyven.business.Permissions;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.config.model.BusinessConfig.DashboardDef;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.config.model.BusinessConfig.FieldDef;
import com.kriyven.config.model.BusinessConfig.InventoryDef;
import com.kriyven.config.model.BusinessConfig.PaymentDef;
import com.kriyven.config.model.BusinessConfig.ReportDef;
import com.kriyven.config.model.BusinessConfig.WidgetDef;
import com.kriyven.workflow.WorkflowRules;
import java.util.List;
import java.util.Objects;

/** Produces the view of a configuration that one member is allowed to see (owners see everything). */
public final class ConfigVisibility {

    private ConfigVisibility() {
    }

    public static BusinessConfig forMember(BusinessConfig c, String role, Permissions p) {
        if (ConfigValidator.OWNER.equals(role)) {
            return c;
        }
        boolean restricted = p.canViewRestricted();
        List<EntityDef> entities = c.entities().stream()
                .filter(e -> p.entities().containsKey(e.key()))
                .map(e -> new EntityDef(e.key(), e.label(), e.pluralLabel(), e.description(), e.icon(), e.titleField(),
                        e.workflow(), visibleFields(e.fields(), restricted), visiblePayment(e, p)))
                .toList();
        List<DashboardDef> dashboards = c.dashboards().stream()
                .map(d -> new DashboardDef(d.key(), d.label(), d.widgets().stream()
                        .filter(w -> widgetVisible(c, w, p))
                        .toList()))
                .toList();
        List<ReportDef> reports = c.reports().stream()
                .filter(r -> p.entities().containsKey(r.entity()))
                .map(r -> {
                    EntityDef e = c.entity(r.entity()).orElseThrow();
                    return new ReportDef(r.key(), r.label(), r.entity(),
                            r.columns().stream().filter(col -> restricted || !isRestricted(e, col)).toList(),
                            r.filters(), r.groupBy(),
                            r.aggregates().stream().filter(a -> restricted || !isRestricted(e, a.field())).toList());
                })
                .toList();
        InventoryDef inventory = new InventoryDef(c.inventory().allowNegativeStock(),
                visibleFields(c.inventory().itemFields(), restricted));
        return new BusinessConfig(c.schemaVersion(), c.businessType(), c.businessLabel(), c.modules(), c.terminology(),
                c.units(), c.categories(), List.of(), entities, c.workflows(), List.of(), dashboards, reports, inventory,
                c.money());
    }

    public static boolean widgetVisible(BusinessConfig c, WidgetDef w, Permissions p) {
        if ("lowStock".equals(w.type())) {
            return c.moduleEnabled("inventory") && p.canInventory("read");
        }
        if (!p.entities().containsKey(w.entity())) {
            return false;
        }
        if (p.canViewRestricted()) {
            return true;
        }
        EntityDef e = c.entity(w.entity()).orElse(null);
        return e != null && !isRestricted(e, w.field()) && !isRestricted(e, w.groupBy());
    }

    public static boolean isRestricted(EntityDef e, String fieldKey) {
        return fieldKey != null && e.field(fieldKey).map(FieldDef::restrictedFlag).orElse(false);
    }

    public static PaymentDef visiblePayment(EntityDef entity, Permissions permissions) {
        var payment = WorkflowRules.payment(entity);
        if (payment == null || permissions.canViewRestricted()) return payment;
        return isRestricted(entity, payment.total()) || isRestricted(entity, payment.received())
                || isRestricted(entity, payment.balance()) ? null : payment;
    }

    private static List<FieldDef> visibleFields(List<FieldDef> fields, boolean restricted) {
        return fields.stream().filter(Objects::nonNull).filter(f -> restricted || !f.restrictedFlag()).toList();
    }
}
