package com.kriyven.workflow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.audit.AuditService;
import com.kriyven.automation.NotificationService;
import com.kriyven.business.AccessContext;
import com.kriyven.config.FieldValues;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.config.model.BusinessConfig.FieldDef;
import com.kriyven.config.model.BusinessConfig.TransitionDef;
import com.kriyven.config.model.BusinessConfig.WorkflowDef;
import com.kriyven.inventory.InventoryService.MoveInput;
import com.kriyven.inventory.InventoryService;
import com.kriyven.records.RecordRepository;
import com.kriyven.records.RecordRow;
import com.kriyven.records.RecordService.RecordView;
import com.kriyven.records.RecordService;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.Db;
import com.kriyven.shared.FieldIssue;
import com.kriyven.workflow.ApprovalRepository.Approval;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Generic stage machine with role checks, required fields and optional approval steps — all from configuration. */
@Service
public class WorkflowService {

    public record TransitionOption(String to, String label, boolean requiresApproval, boolean allowed,
                                   List<String> missingFields, boolean paymentRequired, boolean reviewMaterials) {
    }

    public record ApprovalView(UUID id, UUID recordId, String entity, String recordTitle, String fromStage,
                               String toStage, String status, UUID requestedBy, Instant requestedAt, UUID decidedBy,
                               Instant decidedAt, String comment, String decisionComment) {
    }

    public record TransitionResult(RecordView record, ApprovalView approval) {
    }

    private final RecordService recordService;
    private final RecordRepository records;
    private final ApprovalRepository approvals;
    private final NotificationService notifications;
    private final AuditService audit;
    private final Clock clock;
    private final InventoryService inventory;
    private final ObjectMapper mapper;

    public WorkflowService(RecordService recordService, RecordRepository records, ApprovalRepository approvals,
                           NotificationService notifications, AuditService audit, Clock clock, InventoryService inventory, ObjectMapper mapper) {
        this.recordService = recordService;
        this.records = records;
        this.approvals = approvals;
        this.notifications = notifications;
        this.audit = audit;
        this.clock = clock;
        this.inventory = inventory;
        this.mapper = mapper;
    }

    public List<TransitionOption> options(AccessContext ctx, String entityKey, UUID id) {
        EntityDef e = ctx.entity(entityKey, "read");
        RecordRow row = recordService.load(ctx, e, id);
        Optional<WorkflowDef> wf = ctx.config().workflowOf(e);
        if (wf.isEmpty()) {
            return List.of();
        }
        ObjectNode data = recordService.evaluationData(ctx, e, row);
        boolean canTransition = ctx.permissions().can(e.key(), "transition");
        List<TransitionOption> out = new ArrayList<>();
        for (TransitionDef t : wf.get().transitions()) {
            if (!t.from().equals(data.path("stage").asText())) {
                continue;
            }
            String label = t.label() != null ? t.label() : wf.get().stage(t.to()).map(s -> s.label()).orElse(t.to());
            out.add(new TransitionOption(t.to(), label, needsApproval(ctx, t), canTransition && roleAllowed(ctx, t),
                    missingFields(e, t, data), needsPayment(ctx, e, t, data), reviewMaterials(ctx, e, t)));
        }
        return out;
    }

    @Transactional
    public TransitionResult transition(AccessContext ctx, String entityKey, UUID id, String to, String comment) {
        return transition(ctx, entityKey, id, to, comment, null);
    }

    @Transactional
    public TransitionResult transition(AccessContext ctx, String entityKey, UUID id, String to, String comment,
                                       Map<UUID, BigDecimal> materials) {
        EntityDef e = ctx.entity(entityKey, "transition");
        WorkflowDef wf = ctx.config().workflowOf(e).orElseThrow(() ->
                ApiException.unprocessable("TRANSITION_NOT_ALLOWED", e.label() + " has no workflow"));
        RecordRow row = recordService.loadForUpdate(ctx, e, id);
        ObjectNode data = recordService.evaluationData(ctx, e, row);
        String from = data.path("stage").asText();
        TransitionDef t = wf.transition(from, to).orElseThrow(() -> ApiException.unprocessable(
                "TRANSITION_NOT_ALLOWED", "Cannot move from '" + from + "' to '" + to + "'"));
        if (!roleAllowed(ctx, t)) {
            throw ApiException.forbidden("Your role cannot perform this transition");
        }
        requireFields(ctx, e, t, data);
        validateMaterials(ctx, e, t, materials);
        if (approvals.pendingForRecord(ctx.businessId(), id).isPresent()) {
            throw ApiException.conflict("This record already has a pending approval request");
        }
        if (needsApproval(ctx, t)) {
            Approval approval = new Approval(UUID.randomUUID(), ctx.businessId(), id, e.key(), from, to,
                    "PENDING", truncate(comment), ctx.userId(), clock.instant(), null, null, null,
                    materials == null ? null : Db.json(mapper, mapper.valueToTree(materials)));
            approvals.insert(approval);
            audit.record(ctx.businessId(), ctx.userId(), "APPROVAL_REQUESTED", "record", id.toString(),
                    Map.of("from", from, "to", to, "approvalId", approval.id().toString()));
            String title = RecordService.title(ctx.config(), e, row.data());
            String stageLabel = wf.stage(to).map(s -> s.label()).orElse(to);
            List<String> approvers = new ArrayList<>(t.approval().approverRoles());
            notifications.notifyRoles(ctx.businessId(), approvers,
                    "Approval needed: move " + e.label() + " '" + title + "' to " + stageLabel, id, e.key());
            return new TransitionResult(recordService.view(ctx, e, records.find(ctx.businessId(), id).orElseThrow()),
                    view(ctx, approval));
        }
        RecordRow moved = apply(ctx, e, row, t, comment, null, materials);
        return new TransitionResult(recordService.view(ctx, e, moved), null);
    }

    public List<ApprovalView> list(AccessContext ctx, String status) {
        String normalized = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        return approvals.list(ctx.businessId(), normalized).stream()
                .filter(a -> visible(ctx, a))
                .map(a -> view(ctx, a))
                .toList();
    }

    @Transactional
    public ApprovalView approve(AccessContext ctx, UUID approvalId, String comment) {
        Approval a = pendingApproval(ctx, approvalId);
        EntityDef e = ctx.config().entity(a.entityKey()).orElseThrow(() -> ApiException.conflict("Entity no longer exists"));
        TransitionDef t = transitionOf(ctx, a).orElseThrow(() ->
                ApiException.conflict("This transition is no longer configured; reject the request instead"));
        requireApprover(ctx, a, t);
        RecordRow row = recordService.loadForUpdate(ctx, e, a.recordId());
        ObjectNode data = recordService.evaluationData(ctx, e, row);
        if (!a.fromStage().equals(data.path("stage").asText())) {
            throw ApiException.conflict("The record is no longer in stage '" + a.fromStage() + "'");
        }
        requireFields(ctx, e, t, data);
        Map<UUID, BigDecimal> materials = null;
        if (a.deliveryMaterials() != null) {
            try {
                materials = mapper.readValue(a.deliveryMaterials(), new TypeReference<Map<UUID, BigDecimal>>() {});
            } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
                throw new IllegalStateException("Invalid saved delivery materials", ex);
            }
        }
        // Approvals requested before material review was introduced have no saved selection.
        // Honor the existing request without creating a new stock movement.
        if (materials != null) validateMaterials(ctx, e, t, materials);
        Instant now = clock.instant();
        approvals.decide(a.id(), "APPROVED", ctx.userId(), now, truncate(comment));
        audit.record(ctx.businessId(), ctx.userId(), "APPROVAL_APPROVED", "record", a.recordId().toString(),
                Map.of("approvalId", a.id().toString(), "to", a.toStage()));
        apply(ctx, e, row, t, a.requestComment(), a.id(), materials);
        notifications.notifyUser(ctx.businessId(), a.requestedBy(), "Approved: " + e.label() + " '"
                + RecordService.title(ctx.config(), e, row.data()) + "' moved to " + a.toStage(), a.recordId(), e.key());
        return view(ctx, approvals.find(ctx.businessId(), a.id()).orElseThrow());
    }

    @Transactional
    public ApprovalView reject(AccessContext ctx, UUID approvalId, String comment) {
        Approval a = pendingApproval(ctx, approvalId);
        Optional<TransitionDef> t = transitionOf(ctx, a);
        if (t.isPresent()) {
            requireApprover(ctx, a, t.get());
        } else {
            ctx.requireOwner();
        }
        approvals.decide(a.id(), "REJECTED", ctx.userId(), clock.instant(), truncate(comment));
        audit.record(ctx.businessId(), ctx.userId(), "APPROVAL_REJECTED", "record", a.recordId().toString(),
                Map.of("approvalId", a.id().toString(), "to", a.toStage()));
        notifications.notifyUser(ctx.businessId(), a.requestedBy(), "Rejected: request to move record to "
                + a.toStage() + (comment == null || comment.isBlank() ? "" : " (" + truncate(comment) + ")"),
                a.recordId(), a.entityKey());
        return view(ctx, approvals.find(ctx.businessId(), a.id()).orElseThrow());
    }

    // ---------------------------------------------------------------- internals

    private RecordRow apply(AccessContext ctx, EntityDef e, RecordRow row, TransitionDef transition, String comment,
                            UUID approvalId, Map<UUID, BigDecimal> materials) {
        String to = transition.to();
        if (materials != null) {
            String reason = "Delivered: " + RecordService.title(ctx.config(), e, row.data());
            reason = reason.substring(0, Math.min(300, reason.length()));
            for (var line : new TreeMap<>(materials).entrySet()) {
                inventory.move(ctx, new MoveInput(line.getKey(), "ISSUE", line.getValue(), reason, row.id()),
                        "delivery:" + row.id() + ":" + row.version() + ":" + line.getKey());
            }
        }
        if (!records.update(ctx.businessId(), row.id(), row.version(), to, row.data(), ctx.userId(), clock.instant())) {
            throw ApiException.conflict("This record was changed concurrently; reload and try again");
        }
        Map<String, Object> details = new HashMap<>();
        details.put("from", transition.from());
        details.put("to", to);
        if (comment != null && !comment.isBlank()) {
            details.put("comment", truncate(comment));
        }
        if (approvalId != null) {
            details.put("approvalId", approvalId.toString());
        }
        audit.record(ctx.businessId(), ctx.userId(), "STAGE_CHANGED", "record", row.id().toString(), details);
        RecordRow moved = records.find(ctx.businessId(), row.id()).orElseThrow();
        return recordService.runAutomations(ctx, e, moved, "stageChanged", to);
    }

    private boolean needsApproval(AccessContext ctx, TransitionDef t) {
        return t.approval() != null && ctx.config().moduleEnabled("approvals") && !ctx.owner();
    }

    private static boolean roleAllowed(AccessContext ctx, TransitionDef t) {
        return ctx.owner() || t.roles().isEmpty() || t.roles().contains(ctx.role());
    }

    private static List<String> missingFields(EntityDef e, TransitionDef t, ObjectNode data) {
        List<String> missing = new ArrayList<>();
        for (String key : t.requiredFields()) {
            FieldDef f = e.field(key).orElse(null);
            if (f == null || !FieldValues.hasValue(f, data.get(key))) {
                missing.add(key);
            }
        }
        return missing;
    }

    private static boolean needsPayment(AccessContext ctx, EntityDef e, TransitionDef t, ObjectNode data) {
        return "settle".equals(WorkflowRules.action(ctx.config(), e, t.to())) && WorkflowRules.outstanding(WorkflowRules.payment(e), data);
    }

    private static boolean reviewMaterials(AccessContext ctx, EntityDef e, TransitionDef t) {
        return "deliver".equals(WorkflowRules.action(ctx.config(), e, t.to())) && ctx.config().moduleEnabled("inventory");
    }

    private static void validateMaterials(AccessContext ctx, EntityDef e, TransitionDef t, Map<UUID, BigDecimal> materials) {
        if (!reviewMaterials(ctx, e, t)) {
            if (materials != null && !materials.isEmpty()) throw ApiException.validation("materials", "only accepted at delivery");
            return;
        }
        if (materials == null) throw ApiException.validation("materials", "select materials or confirm that none need issuing");
        if (!materials.isEmpty()) ctx.requireInventory("move");
        if (materials.size() > 100 || materials.values().stream().anyMatch(q -> q == null || q.signum() <= 0)) {
            throw ApiException.validation("materials", "use positive quantities for up to 100 materials");
        }
    }

    private void requireFields(AccessContext ctx, EntityDef e, TransitionDef t, ObjectNode data) {
        if (needsPayment(ctx, e, t, data)) {
            throw ApiException.unprocessable("PAYMENT_OUTSTANDING", "Record the outstanding payment before settling this record");
        }
        List<String> missing = missingFields(e, t, data);
        if (!missing.isEmpty()) {
            List<FieldIssue> issues = missing.stream()
                    .map(k -> new FieldIssue("data." + k, "is required before moving to '" + t.to() + "'"))
                    .toList();
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "TRANSITION_NOT_ALLOWED",
                    "Fill in the required fields first", issues);
        }
    }

    private Approval pendingApproval(AccessContext ctx, UUID id) {
        Approval a = approvals.findForUpdate(ctx.businessId(), id).orElseThrow(() -> ApiException.notFound("Approval"));
        if (!visible(ctx, a)) {
            throw ApiException.notFound("Approval");
        }
        if (!"PENDING".equals(a.status())) {
            throw ApiException.conflict("This request was already " + a.status().toLowerCase());
        }
        return a;
    }

    private Optional<TransitionDef> transitionOf(AccessContext ctx, Approval a) {
        return ctx.config().entity(a.entityKey())
                .flatMap(ctx.config()::workflowOf)
                .flatMap(w -> w.transition(a.fromStage(), a.toStage()))
                .filter(t -> t.approval() != null);
    }

    private static void requireApprover(AccessContext ctx, Approval a, TransitionDef t) {
        if (ctx.owner()) {
            return;
        }
        if (!t.approval().approverRoles().contains(ctx.role())) {
            throw ApiException.forbidden("Your role cannot approve this request");
        }
        if (a.requestedBy().equals(ctx.userId())) {
            throw ApiException.forbidden("You cannot approve your own request");
        }
    }

    private boolean visible(AccessContext ctx, Approval a) {
        if (ctx.owner() || a.requestedBy().equals(ctx.userId())) {
            return true;
        }
        if (!ctx.permissions().can(a.entityKey(), "read")) {
            return false;
        }
        return transitionOf(ctx, a).map(t -> t.approval().approverRoles().contains(ctx.role())).orElse(false);
    }

    private ApprovalView view(AccessContext ctx, Approval a) {
        String title = ctx.config().entity(a.entityKey())
                .flatMap(e -> records.find(ctx.businessId(), a.recordId()).map(r -> RecordService.title(ctx.config(), e, r.data())))
                .orElse("(deleted)");
        return new ApprovalView(a.id(), a.recordId(), a.entityKey(), title, a.fromStage(), a.toStage(), a.status(),
                a.requestedBy(), a.requestedAt(), a.decidedBy(), a.decidedAt(), a.requestComment(), a.decisionComment());
    }

    private static String truncate(String s) {
        return s == null ? null : (s.length() > 500 ? s.substring(0, 500) : s);
    }
}
