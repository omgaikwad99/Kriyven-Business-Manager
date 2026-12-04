package com.kriyven.records;

import com.fasterxml.jackson.databind.JsonNode;
import com.kriyven.audit.AuditService;
import com.kriyven.business.TenantAccess;
import com.kriyven.records.RecordService.ListQuery;
import com.kriyven.records.RecordService.Page;
import com.kriyven.records.RecordService.RecordView;
import com.kriyven.records.RecordService.Related;
import com.kriyven.workflow.WorkflowService;
import com.kriyven.workflow.WorkflowService.TransitionOption;
import com.kriyven.workflow.WorkflowService.TransitionResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/businesses/{businessId}/entities/{entity}/records")
public class RecordController {

    public record CreateRequest(@NotNull JsonNode data) {
    }

    public record UpdateRequest(@NotNull JsonNode data, @NotNull Integer version) {
    }

    public record TransitionRequest(@NotBlank @Size(max = 40) String to, @Size(max = 500) String comment,
                                    @Size(max = 100) Map<UUID, java.math.BigDecimal> materials) {
    }

    private final TenantAccess access;
    private final RecordService records;
    private final WorkflowService workflows;

    public RecordController(TenantAccess access, RecordService records, WorkflowService workflows) {
        this.access = access;
        this.records = records;
        this.workflows = workflows;
    }

    @GetMapping
    public Page list(@PathVariable UUID businessId, @PathVariable String entity,
                     @RequestParam(required = false) String stage, @RequestParam(required = false) String q,
                     @RequestParam(required = false) String sort, @RequestParam(defaultValue = "0") int page,
                     @RequestParam(defaultValue = "50") int size, @RequestParam Map<String, String> params) {
        Map<String, String> filters = new LinkedHashMap<>();
        params.forEach((k, v) -> {
            if (k.startsWith("f.") && k.length() > 2) {
                filters.put(k.substring(2), v);
            }
        });
        return records.list(access.require(businessId), entity, new ListQuery(stage, q, sort, page, size, filters));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RecordView create(@PathVariable UUID businessId, @PathVariable String entity,
                             @Valid @RequestBody CreateRequest request,
                             @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return records.create(access.require(businessId), entity, request.data(), idempotencyKey);
    }

    @GetMapping("/{id}")
    public RecordView get(@PathVariable UUID businessId, @PathVariable String entity, @PathVariable UUID id) {
        return records.get(access.require(businessId), entity, id);
    }

    @PatchMapping("/{id}")
    public RecordView update(@PathVariable UUID businessId, @PathVariable String entity, @PathVariable UUID id,
                             @Valid @RequestBody UpdateRequest request) {
        return records.update(access.require(businessId), entity, id, request.data(), request.version());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID businessId, @PathVariable String entity, @PathVariable UUID id) {
        records.delete(access.require(businessId), entity, id);
    }

    @GetMapping("/{id}/transitions")
    public List<TransitionOption> transitions(@PathVariable UUID businessId, @PathVariable String entity,
                                              @PathVariable UUID id) {
        return workflows.options(access.require(businessId), entity, id);
    }

    @PostMapping("/{id}/transitions")
    public ResponseEntity<TransitionResult> transition(@PathVariable UUID businessId, @PathVariable String entity,
                                                       @PathVariable UUID id,
                                                       @Valid @RequestBody TransitionRequest request) {
        TransitionResult result = workflows.transition(access.require(businessId), entity, id, request.to(),
                request.comment(), request.materials());
        return ResponseEntity.status(result.approval() == null ? HttpStatus.OK : HttpStatus.ACCEPTED).body(result);
    }

    @GetMapping("/{id}/history")
    public List<AuditService.AuditEvent> history(@PathVariable UUID businessId, @PathVariable String entity,
                                                 @PathVariable UUID id) {
        return records.history(access.require(businessId), entity, id);
    }

    @GetMapping("/{id}/related")
    public List<Related> related(@PathVariable UUID businessId, @PathVariable String entity, @PathVariable UUID id) {
        return records.related(access.require(businessId), entity, id);
    }
}
