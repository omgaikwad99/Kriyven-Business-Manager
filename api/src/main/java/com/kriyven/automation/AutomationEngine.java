package com.kriyven.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.audit.AuditService;
import com.kriyven.business.AccessContext;
import com.kriyven.config.FieldValues;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.config.model.BusinessConfig.ActionDef;
import com.kriyven.config.model.BusinessConfig.AutomationDef;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.inventory.InventoryRepository.Item;
import com.kriyven.messaging.OutboxService;
import com.kriyven.messaging.OutboxService.Channel;
import com.kriyven.records.Conditions;
import com.kriyven.records.RecordRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Runs configured trigger → conditions → actions rules. Actions are an allowlist (notify, setField); messages
 * are templates with {{field}} placeholders, never code. Each event runs automations once (no cascades).
 */
@Component
public class AutomationEngine {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([a-zA-Z_][a-zA-Z0-9_]*)\\s*}}");

    private final NotificationService notifications;
    private final AuditService audit;
    private final OutboxService outbox;
    private final RecordRepository records;

    public AutomationEngine(NotificationService notifications, AuditService audit, OutboxService outbox,
                            RecordRepository records) {
        this.notifications = notifications;
        this.audit = audit;
        this.outbox = outbox;
        this.records = records;
    }

    /** Resolves "phone" or "customer.phone" against the record (one reference hop, same business only). */
    private String contact(AccessContext ctx, ObjectNode data, String path) {
        if (path == null) {
            return null;
        }
        String[] parts = path.split("\\.");
        if (parts.length == 1) {
            return data.path(parts[0]).asText(null);
        }
        String refId = data.path(parts[0]).asText(null);
        if (refId == null) {
            return null;
        }
        try {
            return records.find(ctx.businessId(), UUID.fromString(refId))
                    .map(r -> r.data().path(parts[1]).asText(null)).orElse(null);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * @param data the record's data including derived values, plus {@code stage} and {@code title}
     * @return field values to set on the record (empty when no setField actions fired)
     */
    public ObjectNode onRecordEvent(AccessContext ctx, EntityDef entity, UUID recordId, ObjectNode data,
                                    String trigger, String toStage) {
        ObjectNode changes = data.objectNode();
        BusinessConfig config = ctx.config();
        if (!config.moduleEnabled("automations")) {
            return changes;
        }
        for (AutomationDef a : config.automations()) {
            var t = a.trigger();
            if (!a.active() || !trigger.equals(t.type()) || !entity.key().equals(t.entity())) {
                continue;
            }
            if (t.toStage() != null && !t.toStage().equals(toStage)) {
                continue;
            }
            if (!Conditions.all(a.conditions(), data)) {
                continue;
            }
            for (ActionDef action : a.actions()) {
                if ("notify".equals(action.type())) {
                    String message = render(action.message(), key -> display(entity, config, key, data.get(key)));
                    notifications.notifyRoles(ctx.businessId(), action.roles(), message, recordId, entity.key(),
                            action.channels());
                } else if ("sendMessage".equals(action.type())) {
                    String recipient = contact(ctx, data, action.to());
                    if (recipient != null) {
                        String message = render(action.message(), key -> display(entity, config, key, data.get(key)));
                        Channel channel = Channel.valueOf(action.channel().toUpperCase(java.util.Locale.ROOT));
                        outbox.enqueue(ctx.businessId(), channel, recipient, entity.label(), message);
                    }
                } else if ("setField".equals(action.type())) {
                    entity.field(action.field()).ifPresent(f -> {
                        FieldValues.Checked checked = FieldValues.check(f, action.value());
                        if (!checked.failed()) {
                            changes.set(f.key(), checked.value());
                        }
                    });
                }
            }
            audit.record(ctx.businessId(), ctx.userId(), "AUTOMATION_RAN", "record", recordId.toString(),
                    Map.of("automation", a.key(), "trigger", trigger));
        }
        return changes;
    }

    public void onStockLow(AccessContext ctx, Item item) {
        BusinessConfig config = ctx.config();
        if (!config.moduleEnabled("automations")) {
            return;
        }
        for (AutomationDef a : config.automations()) {
            if (!a.active() || !"stockLow".equals(a.trigger().type())) {
                continue;
            }
            for (ActionDef action : a.actions()) {
                if ("notify".equals(action.type())) {
                    String unitLabel = config.unit(item.unit()).map(u -> u.label()).orElse(item.unit());
                    String message = render(action.message(), key -> switch (key) {
                        case "name" -> item.name();
                        case "sku" -> item.sku();
                        case "balance" -> plain(item.balance());
                        case "unit" -> unitLabel;
                        default -> "";
                    });
                    notifications.notifyRoles(ctx.businessId(), action.roles(), message, null, null, action.channels());
                }
            }
            audit.record(ctx.businessId(), ctx.userId(), "AUTOMATION_RAN", "item", item.id().toString(),
                    Map.of("automation", a.key(), "trigger", "stockLow"));
        }
    }

    static String render(String template, Function<String, String> values) {
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String value = values.apply(m.group(1));
            m.appendReplacement(sb, Matcher.quoteReplacement(value == null ? "" : value));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String display(EntityDef entity, BusinessConfig config, String key, JsonNode value) {
        if (value == null || value.isNull()) {
            return "";
        }
        if ("stage".equals(key)) {
            return config.workflowOf(entity).flatMap(w -> w.stage(value.asText())).map(s -> s.label()).orElse(value.asText());
        }
        var field = entity.field(key);
        if (field.isPresent() && "select".equals(field.get().type())) {
            return field.get().option(value.asText()).map(o -> o.label()).orElse(value.asText());
        }
        if (value.isNumber()) {
            return plain(value.decimalValue());
        }
        if (value.isArray()) {
            return String.join(", ", toStrings(value));
        }
        return value.asText();
    }

    private static List<String> toStrings(JsonNode array) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        array.forEach(v -> out.add(v.asText()));
        return out;
    }

    private static String plain(BigDecimal d) {
        return d == null ? "" : d.stripTrailingZeros().toPlainString();
    }
}
