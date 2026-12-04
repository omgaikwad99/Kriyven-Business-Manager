package com.kriyven.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.audit.AuditService;
import com.kriyven.automation.AutomationEngine;
import com.kriyven.business.AccessContext;
import com.kriyven.config.FieldValues;
import com.kriyven.config.model.BusinessConfig.FieldDef;
import com.kriyven.inventory.InventoryRepository.Item;
import com.kriyven.inventory.InventoryRepository.Movement;
import com.kriyven.records.RecordRepository;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.FieldIssue;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Items with configurable units, categories and custom fields; stock is an append-only movement ledger.
 * Movements lock the item row, so concurrent issues cannot oversell, and idempotency keys make retries safe.
 */
@Service
public class InventoryService {

    public record ItemView(UUID id, String sku, String name, String unit, String category,
                           BigDecimal lowStockThreshold, BigDecimal balance, boolean lowStock, ObjectNode data,
                           String barcode) {
    }

    public record MovementView(UUID id, UUID itemId, String type, BigDecimal quantity, BigDecimal balanceAfter,
                               String reason, UUID recordId, UUID createdBy, Instant createdAt) {
    }

    public record MovementResult(MovementView movement, BigDecimal balance) {
    }

    /** barcode: null = unchanged on update, "" = clear. */
    public record ItemInput(String sku, String name, String unit, String category, BigDecimal lowStockThreshold,
                            JsonNode data, String barcode) {
        public ItemInput(String sku, String name, String unit, String category, BigDecimal lowStockThreshold,
                         JsonNode data) {
            this(sku, name, unit, category, lowStockThreshold, data, null);
        }
    }

    public record MoveInput(UUID itemId, String type, BigDecimal quantity, String reason, UUID recordId,
                            BigDecimal expectedBalance) {
        public MoveInput(UUID itemId, String type, BigDecimal quantity, String reason, UUID recordId) {
            this(itemId, type, quantity, reason, recordId, null);
        }
    }

    private static final Pattern SKU = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._\\-/]{0,59}$");
    private static final Pattern BARCODE = Pattern.compile("^[A-Za-z0-9.\\-_/+ ]{3,64}$");
    private static final Set<String> TYPES = Set.of("RECEIPT", "ISSUE", "ADJUSTMENT", "COUNT");

    private final InventoryRepository repo;
    private final RecordRepository records;
    private final AutomationEngine automations;
    private final AuditService audit;
    private final ObjectMapper mapper;
    private final Clock clock;

    public InventoryService(InventoryRepository repo, RecordRepository records, AutomationEngine automations,
                            AuditService audit, ObjectMapper mapper, Clock clock) {
        this.repo = repo;
        this.records = records;
        this.automations = automations;
        this.audit = audit;
        this.mapper = mapper;
        this.clock = clock;
    }

    public List<ItemView> list(AccessContext ctx, String q, String category, boolean lowOnly) {
        return list(ctx, q, category, lowOnly, null);
    }

    public List<ItemView> list(AccessContext ctx, String q, String category, boolean lowOnly, String barcode) {
        ctx.requireInventory("read");
        if (barcode != null && !barcode.isBlank()) {
            return repo.findItemByBarcode(ctx.businessId(), barcode.trim()).map(i -> List.of(view(ctx, i))).orElse(List.of());
        }
        String needle = q == null ? null : q.toLowerCase(Locale.ROOT);
        return repo.listItems(ctx.businessId()).stream()
                .filter(i -> needle == null || i.name().toLowerCase(Locale.ROOT).contains(needle)
                        || i.sku().toLowerCase(Locale.ROOT).contains(needle)
                        || (i.barcode() != null && i.barcode().equals(q.trim())))
                .filter(i -> category == null || category.equals(i.category()))
                .filter(i -> !lowOnly || i.lowStock())
                .map(i -> view(ctx, i))
                .toList();
    }

    public List<ItemView> lowStock(AccessContext ctx) {
        return repo.listItems(ctx.businessId()).stream().filter(Item::lowStock).map(i -> view(ctx, i)).toList();
    }

    public ItemView get(AccessContext ctx, UUID id) {
        ctx.requireInventory("read");
        return view(ctx, item(ctx, id));
    }

    @Transactional
    public ItemView create(AccessContext ctx, ItemInput in) {
        ctx.requireInventory("manage");
        List<FieldIssue> errors = new ArrayList<>();
        UUID itemId = UUID.randomUUID();
        String sku = in.sku() == null || in.sku().isBlank()
                ? "MAT-" + itemId.toString().substring(24).toUpperCase(Locale.ROOT) : in.sku().trim();
        if (!SKU.matcher(sku).matches()) {
            errors.add(new FieldIssue("sku", "must be 1-60 letters, digits or . _ - /"));
        }
        if (in.name() == null || in.name().isBlank() || in.name().length() > 160) {
            errors.add(new FieldIssue("name", "is required (max 160 characters)"));
        }
        var unit = ctx.config().unit(in.unit());
        if (unit.isEmpty()) {
            errors.add(new FieldIssue("unit", "must be one of the configured units"));
        }
        validateCategoryAndThreshold(ctx, in.category(), in.lowStockThreshold(), errors);
        String barcode = barcode(ctx, in.barcode(), null, errors);
        ObjectNode data = mapper.createObjectNode();
        applyData(ctx, data, in.data(), errors);
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        if (repo.findItemBySku(ctx.businessId(), sku).isPresent()) {
            throw ApiException.validation("sku", "an item with this SKU already exists");
        }
        Instant now = clock.instant();
        Item item = new Item(itemId, ctx.businessId(), sku, in.name().strip(), in.unit(), in.category(),
                in.lowStockThreshold(), BigDecimal.ZERO, data, now, now, barcode);
        repo.insertItem(item);
        audit.record(ctx.businessId(), ctx.userId(), "ITEM_CREATED", "item", item.id().toString(), Map.of("sku", sku));
        return view(ctx, item);
    }

    @Transactional
    public ItemView update(AccessContext ctx, UUID id, ItemInput in) {
        ctx.requireInventory("manage");
        Item current = item(ctx, id);
        List<FieldIssue> errors = new ArrayList<>();
        if (in.name() != null && (in.name().isBlank() || in.name().length() > 160)) {
            errors.add(new FieldIssue("name", "must be 1-160 characters"));
        }
        validateCategoryAndThreshold(ctx, in.category(), in.lowStockThreshold(), errors);
        String barcode = in.barcode() == null ? current.barcode() : barcode(ctx, in.barcode(), current.id(), errors);
        ObjectNode data = current.data().deepCopy();
        if (in.data() != null) {
            applyData(ctx, data, in.data(), errors);
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        Item updated = new Item(current.id(), current.businessId(), current.sku(),
                in.name() == null ? current.name() : in.name().strip(), current.unit(),
                in.category() == null ? current.category() : in.category(),
                in.lowStockThreshold() == null ? current.lowStockThreshold() : in.lowStockThreshold(),
                current.balance(), data, current.createdAt(), clock.instant(), barcode);
        repo.updateItem(updated);
        audit.record(ctx.businessId(), ctx.userId(), "ITEM_UPDATED", "item", id.toString(), Map.of());
        return view(ctx, updated);
    }

    @Transactional
    public MovementResult move(AccessContext ctx, MoveInput in, String idempotencyKey) {
        ctx.requireInventory("move");
        String key = idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey.trim();
        if (key != null && key.length() > 100) {
            throw ApiException.validation("Idempotency-Key", "must be at most 100 characters");
        }
        String type = in.type() == null ? "" : in.type().trim().toUpperCase(Locale.ROOT);
        List<FieldIssue> errors = new ArrayList<>();
        if (!TYPES.contains(type)) {
            errors.add(new FieldIssue("type", "must be RECEIPT, ISSUE, ADJUSTMENT or COUNT"));
        }
        if (in.itemId() == null) {
            errors.add(new FieldIssue("itemId", "is required"));
        }
        BigDecimal qty = in.quantity();
        if (qty == null) {
            errors.add(new FieldIssue("quantity", "is required"));
        } else if ("COUNT".equals(type)) {
            if (qty.signum() < 0) errors.add(new FieldIssue("quantity", "remaining stock must be zero or positive"));
        } else if (qty.signum() == 0 || (!"ADJUSTMENT".equals(type) && qty.signum() < 0)) {
            errors.add(new FieldIssue("quantity", "ADJUSTMENT".equals(type) ? "must not be zero" : "must be positive"));
        }
        if (in.reason() != null && in.reason().length() > 300) {
            errors.add(new FieldIssue("reason", "must be at most 300 characters"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        Item item = repo.findItemForUpdate(ctx.businessId(), in.itemId()).orElseThrow(() -> ApiException.notFound("Item"));
        if (key != null) {
            var existing = repo.findMovementByKey(ctx.businessId(), key);
            if (existing.isPresent()) {
                Movement m = existing.get();
                BigDecimal requested = "COUNT".equals(type) ? m.balanceAfter() : m.quantity();
                if (!m.itemId().equals(item.id()) || !m.type().equals(type) || requested.compareTo(signed(type, qty)) != 0) {
                    throw ApiException.conflict("Idempotency key was already used for a different movement");
                }
                return new MovementResult(movementView(m), plain(item.balance()));
            }
        }
        if ("COUNT".equals(type) && in.expectedBalance() != null && item.balance().compareTo(in.expectedBalance()) != 0) {
            throw ApiException.conflict("Stock changed since this count was opened. Check the current balance and enter a fresh count.");
        }
        int decimals = ctx.config().unit(item.unit()).map(u -> u.decimalPlaces()).orElse(4);
        decimals = Math.max(decimals, switch (item.unit()) {
            case "kg" -> 6;
            case "ream", "g", "l" -> 3;
            default -> 0;
        });
        if (qty.stripTrailingZeros().scale() > decimals) {
            throw ApiException.validation("quantity", "unit '" + item.unit() + "' allows at most " + decimals + " decimal places");
        }
        if (in.recordId() != null && records.find(ctx.businessId(), in.recordId()).isEmpty()) {
            throw ApiException.validation("recordId", "record was not found");
        }
        BigDecimal delta = "COUNT".equals(type) ? qty.subtract(item.balance()) : signed(type, qty);
        BigDecimal newBalance = item.balance().add(delta);
        if (newBalance.signum() < 0 && !ctx.config().inventory().negativeStockAllowed()) {
            throw ApiException.unprocessable("INSUFFICIENT_STOCK",
                    "Only " + item.balance().stripTrailingZeros().toPlainString() + " " + item.unit() + " in stock");
        }
        Instant now = clock.instant();
        Movement movement = new Movement(UUID.randomUUID(), ctx.businessId(), item.id(), type, delta, newBalance,
                in.reason(), in.recordId(), key, ctx.userId(), now);
        try {
            repo.insertMovement(movement);
        } catch (DuplicateKeyException race) {
            throw ApiException.conflict("A request with this Idempotency-Key is already being processed; retry");
        }
        repo.updateBalance(ctx.businessId(), item.id(), newBalance, now);
        audit.record(ctx.businessId(), ctx.userId(), "STOCK_MOVED", "item", item.id().toString(),
                Map.of("type", type, "quantity", delta.toPlainString(), "balance", newBalance.toPlainString()));
        Item after = new Item(item.id(), item.businessId(), item.sku(), item.name(), item.unit(), item.category(),
                item.lowStockThreshold(), newBalance, item.data(), item.createdAt(), now, item.barcode());
        if (!item.lowStock() && after.lowStock()) {
            automations.onStockLow(ctx, after);
        }
        return new MovementResult(movementView(movement), plain(newBalance));
    }

    public List<MovementView> movements(AccessContext ctx, UUID itemId) {
        ctx.requireInventory("read");
        return repo.listMovements(ctx.businessId(), itemId, 200).stream().map(InventoryService::movementView).toList();
    }

    // ---------------------------------------------------------------- internals

    private Item item(AccessContext ctx, UUID id) {
        return repo.findItem(ctx.businessId(), id).orElseThrow(() -> ApiException.notFound("Item"));
    }

    /** Validates a barcode; returns null when cleared. Barcodes are unique per business. */
    private String barcode(AccessContext ctx, String raw, UUID selfId, List<FieldIssue> errors) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String code = raw.trim();
        if (!BARCODE.matcher(code).matches()) {
            errors.add(new FieldIssue("barcode", "must be 3-64 letters, digits or . - _ / +"));
            return null;
        }
        repo.findItemByBarcode(ctx.businessId(), code).filter(other -> !other.id().equals(selfId))
                .ifPresent(other -> errors.add(new FieldIssue("barcode", "already used by item " + other.sku())));
        return code;
    }

    private static BigDecimal signed(String type, BigDecimal qty) {
        return "ISSUE".equals(type) ? qty.negate() : qty;
    }

    private static void validateCategoryAndThreshold(AccessContext ctx, String category, BigDecimal threshold,
                                                     List<FieldIssue> errors) {
        if (category != null && ctx.config().category(category).isEmpty()) {
            errors.add(new FieldIssue("category", "must be one of the configured categories"));
        }
        if (threshold != null && threshold.signum() < 0) {
            errors.add(new FieldIssue("lowStockThreshold", "must not be negative"));
        }
    }

    private static void applyData(AccessContext ctx, ObjectNode data, JsonNode input, List<FieldIssue> errors) {
        if (input == null || input.isNull()) {
            return;
        }
        if (!input.isObject()) {
            errors.add(new FieldIssue("data", "must be an object"));
            return;
        }
        for (Iterator<Map.Entry<String, JsonNode>> it = input.fields(); it.hasNext(); ) {
            var entry = it.next();
            FieldDef f = ctx.config().inventory().itemField(entry.getKey()).orElse(null);
            if (f == null) {
                errors.add(new FieldIssue("data." + entry.getKey(), "unknown field"));
                continue;
            }
            if (!ctx.canSee(f)) {
                errors.add(new FieldIssue("data." + entry.getKey(), "you are not allowed to set this field"));
                continue;
            }
            FieldValues.Checked checked = FieldValues.check(f, entry.getValue());
            if (checked.failed()) {
                errors.add(new FieldIssue("data." + entry.getKey(), checked.error()));
            } else if (checked.value() == null) {
                data.remove(entry.getKey());
            } else {
                data.set(entry.getKey(), checked.value());
            }
        }
        for (FieldDef f : ctx.config().inventory().itemFields()) {
            if (f.requiredFlag() && FieldValues.isEmpty(data.get(f.key()))) {
                errors.add(new FieldIssue("data." + f.key(), "is required"));
            }
        }
    }

    private ItemView view(AccessContext ctx, Item i) {
        ObjectNode visible = mapper.createObjectNode();
        for (FieldDef f : ctx.config().inventory().itemFields()) {
            if (ctx.canSee(f) && i.data().has(f.key())) {
                visible.set(f.key(), i.data().get(f.key()));
            }
        }
        return new ItemView(i.id(), i.sku(), i.name(), i.unit(), i.category(), plain(i.lowStockThreshold()),
                plain(i.balance()), i.lowStock(), visible, i.barcode());
    }

    /** Present quantities without meaningless trailing zeros. */
    static BigDecimal plain(BigDecimal value) {
        if (value == null) {
            return null;
        }
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    private static MovementView movementView(Movement m) {
        return new MovementView(m.id(), m.itemId(), m.type(), plain(m.quantity()), plain(m.balanceAfter()), m.reason(),
                m.recordId(), m.createdBy(), m.createdAt());
    }
}
