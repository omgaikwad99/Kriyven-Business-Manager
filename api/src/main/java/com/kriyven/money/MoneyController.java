package com.kriyven.money;

import com.kriyven.business.TenantAccess;
import com.kriyven.money.MoneyService.Entry;
import com.kriyven.money.MoneyService.EntryInput;
import com.kriyven.money.MoneyService.PartyBalance;
import com.kriyven.money.MoneyService.Summary;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/businesses/{businessId}/money")
public class MoneyController {

    public record EntryRequest(@NotBlank String kind, LocalDate date, @NotNull BigDecimal amount, UUID partyRecordId,
                               @Size(max = 160) String partyName, UUID recordId, UUID invoiceId,
                               @Size(max = 40) String category, @Size(max = 16) String mode,
                               @Size(max = 100) String reference, @Size(max = 500) String notes) {
    }

    public record VoidRequest(@NotBlank @Size(max = 300) String reason) {
    }

    private final TenantAccess access;
    private final MoneyService money;

    public MoneyController(TenantAccess access, MoneyService money) {
        this.access = access;
        this.money = money;
    }

    @PostMapping("/entries")
    @ResponseStatus(HttpStatus.CREATED)
    public Entry create(@PathVariable UUID businessId, @Valid @RequestBody EntryRequest r,
                        @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return money.create(access.require(businessId), new EntryInput(r.kind(), r.date(), r.amount(), r.partyRecordId(),
                r.partyName(), r.recordId(), r.invoiceId(), r.category(), r.mode(), r.reference(), r.notes()), idempotencyKey);
    }

    @GetMapping("/entries")
    public List<Entry> list(@PathVariable UUID businessId,
                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                            @RequestParam(required = false) String kind, @RequestParam(required = false) String party,
                            @RequestParam(required = false) UUID recordId, @RequestParam(required = false) UUID invoiceId) {
        return money.list(access.require(businessId), from, to, kind, party, recordId, invoiceId);
    }

    @PostMapping("/entries/{id}/void")
    public Entry voidEntry(@PathVariable UUID businessId, @PathVariable UUID id, @Valid @RequestBody VoidRequest r) {
        return money.voidEntry(access.require(businessId), id, r.reason());
    }

    @GetMapping("/parties")
    public List<PartyBalance> parties(@PathVariable UUID businessId) {
        return money.balances(access.require(businessId));
    }

    @GetMapping("/summary")
    public Summary summary(@PathVariable UUID businessId,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return money.summary(access.require(businessId), from, to);
    }
}
