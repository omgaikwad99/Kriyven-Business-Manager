package com.kriyven.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.kriyven.business.TenantAccess;
import com.kriyven.inventory.InventoryService.ItemInput;
import com.kriyven.inventory.InventoryService.ItemView;
import com.kriyven.inventory.InventoryService.MoveInput;
import com.kriyven.inventory.InventoryService.MovementResult;
import com.kriyven.inventory.InventoryService.MovementView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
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
@RequestMapping("/api/businesses/{businessId}")
public class InventoryController {

    public record CreateItemRequest(@Size(max = 60) String sku, @NotBlank @Size(max = 160) String name,
                                    @NotBlank @Size(max = 40) String unit, @Size(max = 40) String category,
                                    BigDecimal lowStockThreshold, JsonNode data, @Size(max = 64) String barcode) {
    }

    public record UpdateItemRequest(@Size(max = 160) String name, @Size(max = 40) String category,
                                    BigDecimal lowStockThreshold, JsonNode data, @Size(max = 64) String barcode) {
    }

    public record MovementRequest(@NotNull UUID itemId, @NotBlank String type, @NotNull BigDecimal quantity,
                                  @Size(max = 300) String reason, UUID recordId, BigDecimal expectedBalance) {
    }

    private final TenantAccess access;
    private final InventoryService inventory;

    public InventoryController(TenantAccess access, InventoryService inventory) {
        this.access = access;
        this.inventory = inventory;
    }

    @GetMapping("/items")
    public List<ItemView> items(@PathVariable UUID businessId, @RequestParam(required = false) String q,
                                @RequestParam(required = false) String category,
                                @RequestParam(defaultValue = "false") boolean lowOnly,
                                @RequestParam(required = false) String barcode) {
        return inventory.list(access.require(businessId), q, category, lowOnly, barcode);
    }

    @PostMapping("/items")
    @ResponseStatus(HttpStatus.CREATED)
    public ItemView create(@PathVariable UUID businessId, @Valid @RequestBody CreateItemRequest r) {
        return inventory.create(access.require(businessId),
                new ItemInput(r.sku(), r.name(), r.unit(), r.category(), r.lowStockThreshold(), r.data(), r.barcode()));
    }

    @GetMapping("/items/{id}")
    public ItemView item(@PathVariable UUID businessId, @PathVariable UUID id) {
        return inventory.get(access.require(businessId), id);
    }

    @PatchMapping("/items/{id}")
    public ItemView update(@PathVariable UUID businessId, @PathVariable UUID id, @Valid @RequestBody UpdateItemRequest r) {
        return inventory.update(access.require(businessId), id,
                new ItemInput(null, r.name(), null, r.category(), r.lowStockThreshold(), r.data(), r.barcode()));
    }

    @PostMapping("/stock/movements")
    @ResponseStatus(HttpStatus.CREATED)
    public MovementResult move(@PathVariable UUID businessId, @Valid @RequestBody MovementRequest r,
                               @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return inventory.move(access.require(businessId),
                new MoveInput(r.itemId(), r.type(), r.quantity(), r.reason(), r.recordId(), r.expectedBalance()), idempotencyKey);
    }

    @GetMapping("/stock/movements")
    public List<MovementView> movements(@PathVariable UUID businessId, @RequestParam(required = false) UUID itemId) {
        return inventory.movements(access.require(businessId), itemId);
    }
}
