package com.kriyven.records;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.kriyven.audit.AuditService;
import com.kriyven.automation.AutomationEngine;
import com.kriyven.business.AccessContext;
import com.kriyven.config.ConfigValidator;
import com.kriyven.config.ConfigVisibility;
import com.kriyven.config.FieldValues;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.config.model.BusinessConfig.FieldDef;
import com.kriyven.config.model.BusinessConfig.PaymentDef;
import com.kriyven.inventory.InventoryRepository;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.FieldIssue;
import com.kriyven.workflow.ApprovalRepository;
import com.kriyven.workflow.WorkflowRules;
import com.kriyven.workflow.ApprovalRepository.Approval;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Generic, configuration-driven CRUD for any business entity. Contains no industry-specific logic. */
@Service
public class RecordService {

    public record PendingApproval(UUID id, String toStage) {
    }

    public record RecordView(UUID id, String entity, String title, String stage, ObjectNode data,
                             @JsonInclude(JsonInclude.Include.ALWAYS) PendingApproval pendingApproval, int version,
                             Instant createdAt, Instant updatedAt, UUID createdBy, PaymentDef payment, boolean canRecordPayment) {
    }

    public record Page(List<RecordView> items, int total, int page, int size) {
    }

    public record Related(String entity, String via, List<RecordView> records) {
    }

    public record ListQuery(String stage, String q, String sort, int page, int size, Map<String, String> filters) {
    }

    private final RecordRepository records;
    private final DerivedValues derived;
    private final ApprovalRepository approvals;
    private final InventoryRepository inventory;
    private final AutomationEngine automations;
    private final AuditService audit;
    private final com.kriyven.billing.PlanService plans;
    private final ObjectMapper mapper;
    private final Clock clock;

    public RecordService(RecordRepository records, DerivedValues derived, ApprovalRepository approvals,
                         InventoryRepository inventory, AutomationEngine automations, AuditService audit,
                         com.kriyven.billing.PlanService plans, ObjectMapper mapper, Clock clock) {
        this.records = records;
        this.derived = derived;
        this.approvals = approvals;
        this.inventory = inventory;
        this.automations = automations;
        this.audit = audit;
        this.plans = plans;
        this.mapper = mapper;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- reads

    public Page list(AccessContext ctx, String entityKey, ListQuery query) {
        EntityDef e = ctx.entity(entityKey, "read");
        List<RecordView> all = views(ctx, e, records.listByEntity(ctx.businessId(), e.key()));
        List<RecordView> filtered = all.stream().filter(v -> matches(e, v, query)).toList();
        List<RecordView> sorted = new ArrayList<>(filtered);
        if (query.sort() != null && !query.sort().isBlank()) {
            sorted.sort(comparator(query.sort()));
        }
        int size = Math.max(1, Math.min(query.size() <= 0 ? 50 : query.size(), 200));
        int page = Math.max(0, query.page());
        int from = Math.min(page * size, sorted.size());
        int to = Math.min(from + size, sorted.size());
        return new Page(List.copyOf(sorted.subList(from, to)), sorted.size(), page, size);
    }

    public RecordView get(AccessContext ctx, String entityKey, UUID id) {
        EntityDef e = ctx.entity(entityKey, "read");
        return view(ctx, e, load(ctx, e, id));
    }

    public List<Related> related(AccessContext ctx, String entityKey, UUID id) {
        EntityDef e = ctx.entity(entityKey, "read");
        load(ctx, e, id);
        List<Related> out = new ArrayList<>();
        for (EntityDef other : ctx.config().entities()) {
            if (!ctx.permissions().can(other.key(), "read")) {
                continue;
            }
            for (FieldDef f : other.fields()) {
                if ("reference".equals(f.type()) && e.key().equals(f.target()) && ctx.canSee(f)) {
                    List<RecordRow> rows = records.listByEntity(ctx.businessId(), other.key()).stream()
                            .filter(r -> id.toString().equals(r.data().path(f.key()).asText(null)))
                            .toList();
                    out.add(new Related(other.key(), f.key(), views(ctx, other, rows)));
                }
            }
        }
        return out;
    }

    public List<AuditService.AuditEvent> history(AccessContext ctx, String entityKey, UUID id) {
        EntityDef e = ctx.entity(entityKey, "read");
        load(ctx, e, id);
        return audit.forTarget(ctx.businessId(), "record", id.toString());
    }

    // ---------------------------------------------------------------- writes

    @Transactional
    public RecordView create(AccessContext ctx, String entityKey, JsonNode input, String idempotencyKey) {
        EntityDef e = ctx.entity(entityKey, "create");
        String key = normalizeKey(idempotencyKey);
        if (key != null) {
            var existing = records.findByIdempotencyKey(ctx.businessId(), key);
            if (existing.isPresent()) {
                return replay(ctx, e, existing.get());
            }
        }
        plans.checkCanCreateRecord(ctx.businessId());
        ObjectNode data = mapper.createObjectNode();
        for (FieldDef f : e.fields()) {
            if (f.defaultValue() != null && !f.defaultValue().isNull() && !f.derived()) {
                data.set(f.key(), FieldValues.check(f, f.defaultValue()).value());
            }
        }
        List<FieldIssue> errors = new ArrayList<>();
        applyInput(ctx, e, data, input, errors);
        requireComplete(e, data, errors);
        verifyReferences(ctx, e, data, errors);
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        String stage = ctx.config().workflowOf(e).map(w -> w.initialStage()).orElse(null);
        Instant now = clock.instant();
        RecordRow row = new RecordRow(UUID.randomUUID(), ctx.businessId(), e.key(), stage, data, 1, ctx.userId(),
                ctx.userId(), now, now, key);
        try {
            records.insert(row);
        } catch (DuplicateKeyException race) {
            // A concurrent request with the same key won; the client's retry will replay its result.
            throw ApiException.conflict("A request with this Idempotency-Key is already being processed; retry");
        }
        audit.record(ctx.businessId(), ctx.userId(), "RECORD_CREATED", "record", row.id().toString(),
                Map.of("entity", e.key(), "fields", fieldNames(data)));
        row = runAutomations(ctx, e, row, "recordCreated", null);
        return view(ctx, e, row);
    }

    @Transactional
    public RecordView update(AccessContext ctx, String entityKey, UUID id, JsonNode input, Integer version) {
        EntityDef e = ctx.entity(entityKey, "update");
        RecordRow row = loadForUpdate(ctx, e, id);
        if (version == null) {
            throw ApiException.validation("version", "is required");
        }
        if (row.version() != version) {
            throw ApiException.conflict("This record was changed by someone else; reload and try again");
        }
        ObjectNode data = row.data().deepCopy();
        List<FieldIssue> errors = new ArrayList<>();
        Set<String> changed = applyInput(ctx, e, data, input, errors);
        requireComplete(e, data, errors);
        verifyReferences(ctx, e, data, errors);
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        Instant now = clock.instant();
        if (!records.update(ctx.businessId(), id, row.version(), row.stage(), data, ctx.userId(), now)) {
            throw ApiException.conflict("This record was changed by someone else; reload and try again");
        }
        RecordRow updated = loadForUpdate(ctx, e, id);
        audit.record(ctx.businessId(), ctx.userId(), "RECORD_UPDATED", "record", id.toString(),
                Map.of("entity", e.key(), "fields", List.copyOf(changed)));
        updated = runAutomations(ctx, e, updated, "recordUpdated", null);
        return view(ctx, e, updated);
    }

    @Transactional
    public void delete(AccessContext ctx, String entityKey, UUID id) {
        EntityDef e = ctx.entity(entityKey, "delete");
        load(ctx, e, id);
        Instant now = clock.instant();
        records.softDelete(ctx.businessId(), id, ctx.userId(), now);
        approvals.pendingForRecord(ctx.businessId(), id).ifPresent(a ->
                approvals.decide(a.id(), "REJECTED", ctx.userId(), now, "Record deleted"));
        audit.record(ctx.businessId(), ctx.userId(), "RECORD_DELETED", "record", id.toString(), Map.of("entity", e.key()));
    }

    // ---------------------------------------------------------------- shared helpers (also used by workflows)

    public RecordRow load(AccessContext ctx, EntityDef e, UUID id) {
        return records.find(ctx.businessId(), id).filter(r -> r.entityKey().equals(e.key()))
                .orElseThrow(() -> ApiException.notFound("Record"));
    }

    public RecordRow loadForUpdate(AccessContext ctx, EntityDef e, UUID id) {
        return records.findForUpdate(ctx.businessId(), id).filter(r -> r.entityKey().equals(e.key()))
                .orElseThrow(() -> ApiException.notFound("Record"));
    }

    /** Data with derived values plus {@code stage}/{@code title} pseudo-fields, for conditions and templates. */
    public ObjectNode evaluationData(AccessContext ctx, EntityDef e, RecordRow row) {
        ObjectNode data = derived.enrichOne(ctx.businessId(), ctx.config(), e, row);
        data.put("stage", WorkflowRules.stage(ctx.config(), e, row.stage(), data));
        if (!data.has("title")) {
            data.put("title", title(ctx.config(), e, data));
        }
        return data;
    }

    /** Applies once-per-event automations; setField results are saved without re-triggering automations. */
    public RecordRow runAutomations(AccessContext ctx, EntityDef e, RecordRow row, String trigger, String toStage) {
        ObjectNode changes = automations.onRecordEvent(ctx, e, row.id(), evaluationData(ctx, e, row), trigger, toStage);
        if (changes.isEmpty()) {
            return row;
        }
        ObjectNode data = row.data().deepCopy();
        changes.fields().forEachRemaining(entry -> {
            if (entry.getValue() == null || entry.getValue().isNull()) {
                data.remove(entry.getKey());
            } else {
                data.set(entry.getKey(), entry.getValue());
            }
        });
        if (!records.update(ctx.businessId(), row.id(), row.version(), row.stage(), data, ctx.userId(), clock.instant())) {
            throw ApiException.conflict("This record was changed concurrently; reload and try again");
        }
        audit.record(ctx.businessId(), ctx.userId(), "AUTOMATION_SET_FIELDS", "record", row.id().toString(),
                Map.of("fields", fieldNames(changes)));
        return records.find(ctx.businessId(), row.id()).orElseThrow();
    }

    public RecordView view(AccessContext ctx, EntityDef e, RecordRow row) {
        return views(ctx, e, List.of(row)).get(0);
    }

    public List<RecordView> views(AccessContext ctx, EntityDef e, List<RecordRow> rows) {
        Map<UUID, ObjectNode> enriched = derived.enrich(ctx.businessId(), ctx.config(), e, rows);
        Map<UUID, Approval> pending = rows.isEmpty() ? Map.of() : approvals.pendingForEntity(ctx.businessId(), e.key());
        List<RecordView> out = new ArrayList<>(rows.size());
        var payment = ConfigVisibility.visiblePayment(e, ctx.permissions());
        boolean canRecordPayment = canRecordPayment(ctx, e, payment);
        for (RecordRow row : rows) {
            ObjectNode full = enriched.get(row.id());
            ObjectNode visible = mapper.createObjectNode();
            for (FieldDef f : e.fields()) {
                if (ctx.canSee(f) && full.has(f.key())) {
                    visible.set(f.key(), full.get(f.key()));
                }
            }
            Approval a = pending.get(row.id());
            out.add(new RecordView(row.id(), e.key(), title(ctx.config(), e, full), WorkflowRules.stage(ctx.config(), e, row.stage(), full), visible,
                    a == null ? null : new PendingApproval(a.id(), a.toStage()), row.version(), row.createdAt(),
                    row.updatedAt(), row.createdBy(), payment, canRecordPayment));
        }
        return out;
    }

    private static boolean canRecordPayment(AccessContext ctx, EntityDef entity, PaymentDef payment) {
        boolean ledger = ctx.config().moduleEnabled("money") && ctx.permissions().canMoney("record");
        if (payment == null) return ledger && entity.workflow() != null && WorkflowRules.payment(entity) == null;
        var rollup = entity.field(payment.received()).orElseThrow().rollup();
        if (rollup == null) return ledger && ctx.permissions().can(entity.key(), "update");
        var child = ctx.config().entity(rollup.entity()).orElseThrow();
        return ctx.permissions().can(child.key(), "create")
                && child.field(rollup.field()).filter(ctx::canSee).isPresent()
                && child.field(rollup.via()).filter(ctx::canSee).isPresent();
    }

    public static String title(BusinessConfig config, EntityDef e, JsonNode data) {
        JsonNode v = data.get(e.titleField());
        if (FieldValues.isEmpty(v)) {
            return "(untitled)";
        }
        var field = e.field(e.titleField()).orElse(null);
        if (field != null && "select".equals(field.type())) {
            return field.option(v.asText()).map(o -> o.label()).orElse(v.asText());
        }
        if (v.isNumber()) {
            return v.decimalValue().toPlainString();
        }
        return v.asText();
    }

    // ---------------------------------------------------------------- internals

    private RecordView replay(AccessContext ctx, EntityDef e, RecordRow existing) {
        if (!existing.entityKey().equals(e.key())) {
            throw ApiException.conflict("Idempotency key was already used for a different request");
        }
        return view(ctx, e, existing);
    }

    private Set<String> applyInput(AccessContext ctx, EntityDef e, ObjectNode data, JsonNode input,
                                   List<FieldIssue> errors) {
        Set<String> changed = new HashSet<>();
        if (input == null || !input.isObject()) {
            errors.add(new FieldIssue("data", "must be an object"));
            return changed;
        }
        for (Iterator<Map.Entry<String, JsonNode>> it = input.fields(); it.hasNext(); ) {
            var entry = it.next();
            String name = entry.getKey();
            var field = e.field(name);
            if (field.isEmpty()) {
                errors.add(new FieldIssue("data." + name, "unknown field"));
                continue;
            }
            FieldDef f = field.get();
            if (f.derived()) {
                continue;
            }
            if (!ctx.canSee(f)) {
                errors.add(new FieldIssue("data." + name, "you are not allowed to set this field"));
                continue;
            }
            FieldValues.Checked checked = FieldValues.check(f, entry.getValue());
            if (checked.failed()) {
                errors.add(new FieldIssue("data." + name, checked.error()));
            } else if (checked.value() == null) {
                if (data.remove(name) != null) {
                    changed.add(name);
                }
            } else {
                if (!checked.value().equals(data.get(name))) {
                    changed.add(name);
                }
                data.set(name, checked.value());
            }
        }
        return changed;
    }

    private static void requireComplete(EntityDef e, ObjectNode data, List<FieldIssue> errors) {
        for (FieldDef f : e.fields()) {
            if (f.requiredFlag() && FieldValues.isEmpty(data.get(f.key()))) {
                errors.add(new FieldIssue("data." + f.key(), "is required"));
            }
        }
    }

    /** References must point at live records of the configured target entity within the same business. */
    private void verifyReferences(AccessContext ctx, EntityDef e, ObjectNode data, List<FieldIssue> errors) {
        for (FieldDef f : e.fields()) {
            if (!"reference".equals(f.type()) || FieldValues.isEmpty(data.get(f.key()))) {
                continue;
            }
            UUID target = UUID.fromString(data.get(f.key()).asText());
            boolean ok = ConfigValidator.ITEM_TARGET.equals(f.target())
                    ? inventory.findItem(ctx.businessId(), target).isPresent()
                    : records.find(ctx.businessId(), target).filter(r -> r.entityKey().equals(f.target())).isPresent();
            if (!ok) {
                errors.add(new FieldIssue("data." + f.key(), "referenced record was not found"));
            }
        }
    }

    private boolean matches(EntityDef e, RecordView v, ListQuery query) {
        if (query.stage() != null && !query.stage().isBlank() && !query.stage().equals(v.stage())) {
            return false;
        }
        if (query.q() != null && !query.q().isBlank()) {
            String needle = query.q().toLowerCase(Locale.ROOT);
            boolean hit = v.title().toLowerCase(Locale.ROOT).contains(needle);
            for (FieldDef f : e.fields()) {
                JsonNode value = v.data().get(f.key());
                if (!hit && value != null && value.isTextual() && !"reference".equals(f.type())
                        && value.asText().toLowerCase(Locale.ROOT).contains(needle)) {
                    hit = true;
                }
            }
            if (!hit) {
                return false;
            }
        }
        if (query.filters() != null) {
            for (var filter : query.filters().entrySet()) {
                var field = e.field(filter.getKey());
                if (field.isEmpty()) {
                    throw ApiException.validation("f." + filter.getKey(), "unknown field");
                }
                JsonNode expected = "boolean".equals(field.get().type())
                        ? BooleanNode.valueOf(Boolean.parseBoolean(filter.getValue()))
                        : TextNode.valueOf(filter.getValue());
                if (!Conditions.matches(v.data().get(filter.getKey()), expected)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Comparator<RecordView> comparator(String sort) {
        boolean desc = sort.startsWith("-");
        String key = desc ? sort.substring(1) : sort;
        Comparator<Object> keys = RecordService::compareKeys;
        return Comparator.comparing((RecordView v) -> sortKey(v, key), Comparator.nullsLast(desc ? keys.reversed() : keys));
    }

    private static Object sortKey(RecordView v, String key) {
        return switch (key) {
            case "title" -> v.title().toLowerCase(Locale.ROOT);
            case "stage" -> v.stage();
            case "createdAt" -> v.createdAt();
            case "updatedAt" -> v.updatedAt();
            default -> {
                JsonNode value = v.data().get(key);
                if (FieldValues.isEmpty(value)) {
                    yield null;
                }
                yield value.isNumber() ? value.decimalValue() : value.asText().toLowerCase(Locale.ROOT);
            }
        };
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int compareKeys(Object a, Object b) {
        if (a instanceof BigDecimal x && b instanceof BigDecimal y) {
            return x.compareTo(y);
        }
        if (a.getClass().equals(b.getClass()) && a instanceof Comparable ca) {
            return ca.compareTo(b);
        }
        return a.toString().compareTo(b.toString());
    }

    private static List<String> fieldNames(ObjectNode data) {
        List<String> names = new ArrayList<>();
        data.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static String normalizeKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String trimmed = key.trim();
        if (trimmed.length() > 100) {
            throw ApiException.validation("Idempotency-Key", "must be at most 100 characters");
        }
        return trimmed;
    }
}
