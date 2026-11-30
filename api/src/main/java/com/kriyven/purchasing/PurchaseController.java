package com.kriyven.purchasing;

import com.kriyven.business.TenantAccess;
import com.kriyven.purchasing.PurchaseService.ConfirmInput;
import com.kriyven.purchasing.PurchaseService.ConfirmLine;
import com.kriyven.purchasing.PurchaseService.DraftView;
import com.kriyven.purchasing.PurchaseService.ReceiptView;
import com.kriyven.shared.KriyvenProperties;
import com.kriyven.shared.RateLimiter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/businesses/{businessId}/purchases")
public class PurchaseController {

    public record DraftRequest(UUID documentId) {
    }

    public record ConfirmRequest(@Size(max = 160) String supplierName, @Size(max = 15) String supplierGstin,
                                 UUID partyRecordId, @Size(max = 60) String invoiceNumber, LocalDate invoiceDate,
                                 BigDecimal total, @NotEmpty @Size(max = 100) List<ConfirmLine> lines,
                                 BigDecimal paidAmount, @Size(max = 16) String paymentMode) {
    }

    private final TenantAccess access;
    private final PurchaseService purchases;
    private final RateLimiter rateLimiter;
    private final KriyvenProperties properties;

    public PurchaseController(TenantAccess access, PurchaseService purchases, RateLimiter rateLimiter,
                              KriyvenProperties properties) {
        this.access = access;
        this.purchases = purchases;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
    }

    @PostMapping("/drafts")
    @ResponseStatus(HttpStatus.CREATED)
    public DraftView createDraft(@PathVariable UUID businessId, @RequestBody(required = false) DraftRequest r) {
        var ctx = access.require(businessId);
        if (r != null && r.documentId() != null) {
            rateLimiter.check("ai-business:" + businessId, properties.rateLimit().aiPerMinute());
        }
        return purchases.createDraft(ctx, r == null ? null : r.documentId());
    }

    @GetMapping("/drafts")
    public List<DraftView> drafts(@PathVariable UUID businessId, @RequestParam(required = false) String status) {
        return purchases.drafts(access.require(businessId), status);
    }

    @GetMapping("/drafts/{id}")
    public DraftView draft(@PathVariable UUID businessId, @PathVariable UUID id) {
        return purchases.draft(access.require(businessId), id);
    }

    @PostMapping("/drafts/{id}/discard")
    public DraftView discard(@PathVariable UUID businessId, @PathVariable UUID id) {
        return purchases.discard(access.require(businessId), id);
    }

    @PostMapping("/drafts/{id}/confirm")
    @ResponseStatus(HttpStatus.CREATED)
    public ReceiptView confirm(@PathVariable UUID businessId, @PathVariable UUID id, @Valid @RequestBody ConfirmRequest r) {
        return purchases.confirm(access.require(businessId), id, new ConfirmInput(r.supplierName(), r.supplierGstin(),
                r.partyRecordId(), r.invoiceNumber(), r.invoiceDate(), r.total(), r.lines(), r.paidAmount(), r.paymentMode()));
    }

    @GetMapping
    public List<ReceiptView> receipts(@PathVariable UUID businessId) {
        return purchases.receipts(access.require(businessId));
    }

    @GetMapping("/{id}")
    public ReceiptView receipt(@PathVariable UUID businessId, @PathVariable UUID id) {
        return purchases.receipt(access.require(businessId), id);
    }
}
