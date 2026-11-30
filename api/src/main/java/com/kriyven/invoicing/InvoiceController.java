package com.kriyven.invoicing;

import com.kriyven.business.TenantAccess;
import com.kriyven.invoicing.BusinessProfileService.Profile;
import com.kriyven.invoicing.InvoiceService.BuyerInput;
import com.kriyven.invoicing.InvoiceService.InvoiceInput;
import com.kriyven.invoicing.InvoiceService.InvoiceSummary;
import com.kriyven.invoicing.InvoiceService.InvoiceView;
import com.kriyven.invoicing.InvoiceService.LineInput;
import com.kriyven.invoicing.InvoiceService.SendResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/businesses/{businessId}")
public class InvoiceController {

    public record ProfileRequest(@Size(max = 160) String legalName, @Size(max = 15) String gstin,
                                 @Size(max = 500) String address, @Size(max = 2) String stateCode,
                                 @Size(max = 20) String phone, @Size(max = 254) String email,
                                 @Size(max = 100) String upiId, @Size(max = 5) String invoicePrefix,
                                 @Size(max = 500) String invoiceTerms) {
    }

    public record InvoiceRequest(@NotNull @Valid BuyerInput buyer, LocalDate invoiceDate, LocalDate dueDate,
                                 UUID recordId, @Size(max = 500) String notes, boolean deductStock,
                                 @NotEmpty @Size(max = 100) List<LineInput> lines) {
    }

    public record CancelRequest(@NotBlank @Size(max = 300) String reason) {
    }

    public record SendRequest(@NotEmpty List<String> channels, @Size(max = 20) String phone,
                              @Size(max = 254) String email) {
    }

    private final TenantAccess access;
    private final BusinessProfileService profiles;
    private final InvoiceService invoices;

    public InvoiceController(TenantAccess access, BusinessProfileService profiles, InvoiceService invoices) {
        this.access = access;
        this.profiles = profiles;
        this.invoices = invoices;
    }

    @GetMapping("/profile")
    public Profile profile(@PathVariable UUID businessId) {
        access.require(businessId);
        return profiles.get(businessId);
    }

    @PutMapping("/profile")
    public Profile updateProfile(@PathVariable UUID businessId, @Valid @RequestBody ProfileRequest r) {
        return profiles.update(access.require(businessId), new Profile(null, r.legalName(), r.gstin(), r.address(),
                r.stateCode(), r.phone(), r.email(), r.upiId(), r.invoicePrefix(), r.invoiceTerms()));
    }

    @PostMapping("/invoices")
    @ResponseStatus(HttpStatus.CREATED)
    public InvoiceView create(@PathVariable UUID businessId, @Valid @RequestBody InvoiceRequest r,
                              @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return invoices.create(access.require(businessId), new InvoiceInput(r.buyer(), r.invoiceDate(), r.dueDate(),
                r.recordId(), r.notes(), r.deductStock(), r.lines()), idempotencyKey);
    }

    @GetMapping("/invoices")
    public List<InvoiceSummary> list(@PathVariable UUID businessId, @RequestParam(required = false) String status,
                                     @RequestParam(required = false) String q) {
        return invoices.list(access.require(businessId), status, q);
    }

    @GetMapping("/invoices/{id}")
    public InvoiceView get(@PathVariable UUID businessId, @PathVariable UUID id) {
        return invoices.get(access.require(businessId), id);
    }

    @PostMapping("/invoices/{id}/cancel")
    public InvoiceView cancel(@PathVariable UUID businessId, @PathVariable UUID id, @Valid @RequestBody CancelRequest r) {
        return invoices.cancel(access.require(businessId), id, r.reason());
    }

    @PostMapping("/invoices/{id}/send")
    public SendResult send(@PathVariable UUID businessId, @PathVariable UUID id, @Valid @RequestBody SendRequest r) {
        return invoices.send(access.require(businessId), id, r.channels(), r.phone(), r.email());
    }
}
