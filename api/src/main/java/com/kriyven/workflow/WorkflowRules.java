package com.kriyven.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.kriyven.config.FieldValues;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.config.model.BusinessConfig.FieldDef;
import com.kriyven.config.model.BusinessConfig.PaymentDef;
import com.kriyven.config.model.BusinessConfig.StageDef;
import java.util.Set;
import java.util.regex.Pattern;

public final class WorkflowRules {
    private WorkflowRules() {}

    private static final Pattern DIFFERENCE = Pattern.compile("^\\s*(\\w+)\\s*-\\s*(\\w+)\\s*$");
    private static final Set<String> BALANCES = Set.of("due", "dues", "balanceDue", "balance", "receivable", "outstanding");
    private static final Set<String> RECEIVED = Set.of("paid", "advance", "received", "paymentsReceived", "amountPaid");

    /** Compatibility for saved configurations that predate explicit payment mappings. */
    public static PaymentDef payment(EntityDef entity) {
        if (entity.payment() != null) return entity.payment();
        for (FieldDef field : entity.fields()) {
            if (!BALANCES.contains(field.key()) || field.formula() == null) continue;
            var m = DIFFERENCE.matcher(field.formula());
            if (!m.matches() || !RECEIVED.contains(m.group(2))) continue;
            if (entity.field(m.group(1)).filter(f -> "money".equals(f.type())).isEmpty()) continue;
            if (entity.field(m.group(2)).filter(f -> "money".equals(f.type())
                    || f.rollup() != null && "sum".equals(f.rollup().fn())).isEmpty()) continue;
            return new PaymentDef(m.group(1), m.group(2), field.key(), "dues".equals(field.key()) && "agreedAmount".equals(m.group(1)));
        }
        return null;
    }

    public static String action(BusinessConfig config, EntityDef entity, String stage) {
        return config.workflowOf(entity).flatMap(w -> w.stage(stage)).map(WorkflowRules::action).orElse("none");
    }

    private static String action(StageDef stage) {
        if (stage.action() != null) return stage.action();
        return switch (stage.key()) {
            case "paid", "fullyPaid", "settled" -> "settle";
            case "delivered", "completed", "done", "fulfilled" -> "deliver";
            case "cancelled", "canceled", "rejected", "failed", "void", "voided", "lost", "archived" -> "none";
            default -> Boolean.TRUE.equals(stage.terminal()) ? "deliver" : "none";
        };
    }

    public static boolean outstanding(PaymentDef p, JsonNode data) {
        if (p == null) return false;
        var total = FieldValues.decimal(data.get(p.total()));
        var received = FieldValues.decimal(data.get(p.received()));
        return total == null || total.signum() <= 0 || received == null || received.compareTo(total) < 0;
    }

    public static String stage(BusinessConfig config, EntityDef entity, String stored, JsonNode data) {
        if (stored == null || !"settle".equals(action(config, entity, stored)) || !outstanding(payment(entity), data)) return stored;
        // Only recover when the previous stage is unambiguous.
        var sources = config.workflowOf(entity).orElseThrow().transitions().stream()
                .filter(t -> stored.equals(t.to())).map(t -> t.from()).distinct().toList();
        return sources.size() == 1 ? sources.get(0) : stored;
    }
}
