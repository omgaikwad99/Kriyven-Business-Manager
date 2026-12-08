package com.kriyven.purchasing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.ai.AiProvider;
import com.kriyven.ai.AiProvider.AiUnavailableException;
import com.kriyven.ai.AiProvider.DocumentInput;
import com.kriyven.audit.AuditService;
import com.kriyven.business.AccessContext;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.documents.DocumentService;
import com.kriyven.documents.DocumentService.DocumentContent;
import com.kriyven.inventory.InventoryRepository;
import com.kriyven.inventory.InventoryRepository.Item;
import com.kriyven.inventory.InventoryService;
import com.kriyven.inventory.InventoryService.ItemInput;
import com.kriyven.inventory.InventoryService.MoveInput;
import com.kriyven.inventory.StockUnits;
import com.kriyven.invoicing.Gst;
import com.kriyven.money.MoneyService;
import com.kriyven.money.MoneyService.Party;
import com.kriyven.money.MoneyService.Posting;
import com.kriyven.records.RecordRepository;
import com.kriyven.records.RecordService;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.Db;
import com.kriyven.shared.FieldIssue;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Photo of a supplier bill → reviewed draft → stock. AI only proposes a draft; nothing touches stock or money until
 * a person confirms. Confirmation is atomic and idempotent (retrying returns the same result), and a supplier's
 * invoice number can only be recorded once.
 */
@Service
public class PurchaseService {

    private static final Logger log = LoggerFactory.getLogger(PurchaseService.class);

    public record DraftLine(String description, BigDecimal quantity, String unit, BigDecimal unitPrice,
                            BigDecimal lineTotal, UUID itemId, String itemName, String itemSku, String itemUnit,
                            String match) {
    }

    public record DraftView(UUID id, String status, UUID documentId, String provider, String supplierName,
                            String supplierGstin, UUID partyRecordId, String invoiceNumber, LocalDate invoiceDate,
                            BigDecimal total, BigDecimal linesTotal, List<DraftLine> lines, List<String> uncertain,
                            List<String> warnings, String note, UUID resultId, Instant createdAt) {
    }

    public record NewItem(String sku, String name, String unit, String category) {
    }

    public record ConfirmLine(UUID itemId, NewItem newItem, String description, BigDecimal quantity,
                              BigDecimal unitPrice) {
    }

    public record ConfirmInput(String supplierName, String supplierGstin, UUID partyRecordId, String invoiceNumber,
                               LocalDate invoiceDate, BigDecimal total, List<ConfirmLine> lines, BigDecimal paidAmount,
                               String paymentMode) {
    }

    public record ReceiptLineView(int lineNo, UUID itemId, String itemName, String description, BigDecimal quantity,
                                  BigDecimal unitPrice, BigDecimal lineTotal) {
    }

    public record ReceiptView(UUID id, String supplierName, String supplierGstin, UUID partyRecordId,
                              String invoiceNumber, LocalDate invoiceDate, BigDecimal total, UUID documentId,
                              UUID draftId, List<ReceiptLineView> lines, boolean billRecorded, Instant createdAt) {
    }

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final AiProvider ai;
    private final DocumentService documents;
    private final InventoryService inventory;
    private final InventoryRepository items;
    private final RecordRepository records;
    private final MoneyService money;
    private final AuditService audit;
    private final Clock clock;

    public PurchaseService(JdbcClient jdbc, ObjectMapper mapper, AiProvider ai, DocumentService documents,
                           InventoryService inventory, InventoryRepository items, RecordRepository records,
                           MoneyService money, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.ai = ai;
        this.documents = documents;
        this.inventory = inventory;
        this.items = items;
        this.records = records;
        this.money = money;
        this.audit = audit;
        this.clock = clock;
    }

    /** Reads the document with AI (when given) and stores a draft for review. */
    @Transactional
    public DraftView createDraft(AccessContext ctx, UUID documentId) {
        ctx.requireInventory("move");
        JsonNode extracted;
        String provider = ai.name();
        String note = null;
        if (documentId == null) {
            extracted = mapper.createObjectNode().set("lines", mapper.createArrayNode());
            provider = "manual";
        } else {
            DocumentContent doc = documents.get(ctx, documentId);
            try {
                extracted = ai.extractInvoice(new DocumentInput(doc.meta().contentType(), doc.content(), doc.meta().fileName()));
                if (extracted == null || !extracted.isObject()) {
                    throw new AiUnavailableException("No result", null);
                }
            } catch (AiUnavailableException e) {
                log.warn("Invoice extraction unavailable ({}): {}", provider, e.getMessage());
                extracted = mapper.createObjectNode().set("lines", mapper.createArrayNode());
                note = "Automatic reading is unavailable right now. Please type the lines.";
            }
        }
        if (note == null && extracted.hasNonNull("note")) {
            note = truncate(extracted.path("note").asText(), 300);
        }
        DraftView draft = review(ctx, UUID.randomUUID(), "DRAFT", documentId, provider, extracted, note, null, clock.instant());
        ObjectNode stored = mapper.valueToTree(draft);
        jdbc.sql("""
                        insert into ai_drafts (id, business_id, kind, status, document_id, provider, draft_json, warnings_json,
                                               created_by, created_at)
                        values (?, ?, 'PURCHASE', 'DRAFT', ?, ?, ?, ?, ?, ?)""")
                .params(draft.id(), ctx.businessId(), documentId, provider, Db.json(mapper, stored),
                        Db.json(mapper, mapper.valueToTree(draft.warnings())), ctx.userId(), Db.ts(draft.createdAt()))
                .update();
        audit.record(ctx.businessId(), ctx.userId(), "PURCHASE_DRAFTED", "draft", draft.id().toString(),
                Map.of("provider", provider, "lines", draft.lines().size()));
        return draft;
    }

    public List<DraftView> drafts(AccessContext ctx, String status) {
        ctx.requireInventory("read");
        String s = status == null || status.isBlank() ? "DRAFT" : status.trim().toUpperCase(Locale.ROOT);
        return jdbc.sql("""
                        select * from ai_drafts where business_id = ? and kind = 'PURCHASE' and status = ?
                        order by created_at desc limit 100""")
                .params(ctx.businessId(), s).query((rs, i) -> draftOf(ctx, rs)).list();
    }

    public DraftView draft(AccessContext ctx, UUID id) {
        ctx.requireInventory("read");
        return jdbc.sql("select * from ai_drafts where business_id = ? and id = ? and kind = 'PURCHASE'")
                .params(ctx.businessId(), id).query((rs, i) -> draftOf(ctx, rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Draft"));
    }

    @Transactional
    public DraftView discard(AccessContext ctx, UUID id) {
        ctx.requireInventory("move");
        int n = jdbc.sql("""
                        update ai_drafts set status = 'DISCARDED', decided_by = ?, decided_at = ?
                        where business_id = ? and id = ? and kind = 'PURCHASE' and status = 'DRAFT'""")
                .params(ctx.userId(), Db.ts(clock.instant()), ctx.businessId(), id).update();
        DraftView d = draft(ctx, id);
        if (n == 0 && !"DISCARDED".equals(d.status())) {
            throw ApiException.conflict("This draft was already confirmed");
        }
        return d;
    }

    @Transactional
    public ReceiptView confirm(AccessContext ctx, UUID draftId, ConfirmInput in) {
        ctx.requireInventory("move");
        var row = jdbc.sql("""
                        select status, document_id, result_id from ai_drafts
                        where business_id = ? and id = ? and kind = 'PURCHASE' for update""")
                .params(ctx.businessId(), draftId)
                .query((rs, i) -> new Object[]{rs.getString("status"), Db.uuid(rs, "document_id"), Db.uuid(rs, "result_id")})
                .optional().orElseThrow(() -> ApiException.notFound("Draft"));
        if ("CONFIRMED".equals(row[0])) {
            return receipt(ctx, (UUID) row[2]);
        }
        if ("DISCARDED".equals(row[0])) {
            throw ApiException.conflict("This draft was discarded");
        }
        UUID documentId = (UUID) row[1];
        List<FieldIssue> errors = new ArrayList<>();
        String supplier = blank(in.supplierName());
        if (supplier == null || supplier.length() > 160) {
            errors.add(new FieldIssue("supplierName", "is required (max 160 characters)"));
        }
        String gstin = blank(in.supplierGstin()) == null ? null : in.supplierGstin().trim().toUpperCase(Locale.ROOT);
        if (gstin != null && !Gst.validGstin(gstin)) {
            errors.add(new FieldIssue("supplierGstin", "is not a valid GSTIN"));
        }
        String invoiceNo = blank(in.invoiceNumber());
        if (invoiceNo != null && invoiceNo.length() > 60) {
            errors.add(new FieldIssue("invoiceNumber", "must be at most 60 characters"));
        }
        if (in.invoiceDate() != null && in.invoiceDate().isAfter(money.today().plusDays(1))) {
            errors.add(new FieldIssue("invoiceDate", "must not be in the future"));
        }
        List<ConfirmLine> lines = in.lines() == null ? List.of() : in.lines();
        if (lines.isEmpty() || lines.size() > 100) {
            errors.add(new FieldIssue("lines", "must have 1 to 100 lines"));
        }
        BigDecimal linesTotal = BigDecimal.ZERO;
        boolean needsPrice = ctx.config().moduleEnabled("money") && ctx.permissions().canMoney("record") && in.total() == null;
        for (int n = 0; n < lines.size(); n++) {
            ConfirmLine l = lines.get(n);
            String p = "lines[" + n + "]";
            if ((l.itemId() == null) == (l.newItem() == null)) {
                errors.add(new FieldIssue(p, "choose an existing item or create a new one"));
            } else if (l.itemId() != null && items.findItem(ctx.businessId(), l.itemId()).isEmpty()) {
                errors.add(new FieldIssue(p + ".itemId", "item was not found"));
            }
            if (l.quantity() == null || l.quantity().signum() <= 0) {
                errors.add(new FieldIssue(p + ".quantity", "must be greater than zero"));
            }
            if (l.unitPrice() != null && (l.unitPrice().signum() < 0 || l.unitPrice().stripTrailingZeros().scale() > 2)) {
                errors.add(new FieldIssue(p + ".unitPrice", "must be zero or more with at most 2 decimals"));
            } else if (needsPrice && l.unitPrice() == null) {
                errors.add(new FieldIssue(p + ".unitPrice", "enter a unit price or the bill total"));
            }
            if (l.description() != null && l.description().length() > 200) {
                errors.add(new FieldIssue(p + ".description", "must be at most 200 characters"));
            }
            if (l.quantity() != null && l.unitPrice() != null && l.quantity().signum() > 0) {
                linesTotal = linesTotal.add(l.quantity().multiply(l.unitPrice()));
            }
        }
        BigDecimal total = in.total() != null ? in.total() : linesTotal;
        if (total.signum() < 0 || total.stripTrailingZeros().scale() > 2 && in.total() != null) {
            errors.add(new FieldIssue("total", "must be zero or more with at most 2 decimals"));
        }
        total = MoneyService.money(total.max(BigDecimal.ZERO));
        BigDecimal paid = in.paidAmount() == null ? BigDecimal.ZERO : in.paidAmount();
        if (paid.signum() > 0 && !ctx.config().moduleEnabled("money")) {
            errors.add(new FieldIssue("paidAmount", "enable the money module to record a payment"));
        } else if (paid.signum() > 0) {
            ctx.requireMoney("record");
        }
        if (paid.stripTrailingZeros().scale() > 2) {
            errors.add(new FieldIssue("paidAmount", "must have at most 2 decimals"));
        }
        if (paid.signum() < 0 || paid.compareTo(total) > 0) {
            errors.add(new FieldIssue("paidAmount", "must be between 0 and the total"));
        }
        String mode = blank(in.paymentMode()) == null ? "cash" : in.paymentMode().trim().toLowerCase(Locale.ROOT);
        if (!MoneyService.MODES.contains(mode)) {
            errors.add(new FieldIssue("paymentMode", "must be one of " + MoneyService.MODES));
        }
        Party party = null;
        if (in.partyRecordId() != null && ctx.config().moduleEnabled("money")) {
            try {
                party = money.resolveParty(ctx, in.partyRecordId(), null);
            } catch (ApiException e) {
                errors.addAll(e.errors());
            }
        } else if (in.partyRecordId() != null && records.find(ctx.businessId(), in.partyRecordId()).isEmpty()) {
            errors.add(new FieldIssue("partyRecordId", "record was not found"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        String dedupe = invoiceNo == null ? null
                : truncate((in.partyRecordId() != null ? "r:" + in.partyRecordId() : MoneyService.nameParty(supplier).key())
                + "|" + invoiceNo.toLowerCase(Locale.ROOT).replaceAll("\\s+", ""), 240);
        if (dedupe != null && jdbc.sql("select count(*) from purchase_receipts where business_id = ? and dedupe_key = ?")
                .params(ctx.businessId(), dedupe).query(Integer.class).single() > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "DUPLICATE_INVOICE",
                    "Invoice " + invoiceNo + " from " + supplier + " was already recorded");
        }

        UUID receiptId = UUID.randomUUID();
        Instant now = clock.instant();
        try {
            jdbc.sql("""
                            insert into purchase_receipts (id, business_id, supplier_name, supplier_gstin, party_record_id,
                                invoice_number, invoice_date, total, dedupe_key, document_id, draft_id, created_by, created_at)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(receiptId, ctx.businessId(), supplier, gstin, in.partyRecordId(), invoiceNo, in.invoiceDate(),
                            total, dedupe, documentId, draftId, ctx.userId(), Db.ts(now))
                    .update();
        } catch (DuplicateKeyException race) {
            throw new ApiException(HttpStatus.CONFLICT, "DUPLICATE_INVOICE", "This invoice is already being recorded");
        }
        String reason = "Purchase " + (invoiceNo != null ? invoiceNo + " " : "") + "from " + supplier;
        for (int n = 0; n < lines.size(); n++) {
            ConfirmLine l = lines.get(n);
            UUID itemId = l.itemId();
            if (itemId == null) {
                NewItem ni = l.newItem();
                itemId = inventory.create(ctx, new ItemInput(ni.sku(), ni.name(), ni.unit(), ni.category(), null, null)).id();
            }
            var moved = inventory.move(ctx, new MoveInput(itemId, "RECEIPT", l.quantity(), truncate(reason, 300), null),
                    "draft:" + draftId + ":line:" + (n + 1));
            BigDecimal lineTotal = l.unitPrice() == null ? null : MoneyService.money(l.quantity().multiply(l.unitPrice()));
            jdbc.sql("""
                            insert into purchase_receipt_lines (id, receipt_id, business_id, line_no, item_id, description,
                                quantity, unit_price, line_total, movement_id)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(UUID.randomUUID(), receiptId, ctx.businessId(), n + 1, itemId, blank(l.description()),
                            l.quantity(), l.unitPrice() == null ? null : MoneyService.money(l.unitPrice()), lineTotal,
                            moved.movement().id())
                    .update();
        }
        if (ctx.config().moduleEnabled("money") && ctx.permissions().canMoney("record") && total.signum() > 0) {
            Party p = party != null ? party : MoneyService.nameParty(supplier);
            LocalDate date = in.invoiceDate() != null ? in.invoiceDate() : money.today();
            money.post(ctx.businessId(), ctx.userId(), new Posting("BILL", date, total, p, null, null, receiptId, null,
                    null, invoiceNo, "Purchase from " + supplier, null, "purchase:" + receiptId + ":bill"));
            if (paid.signum() > 0) {
                money.post(ctx.businessId(), ctx.userId(), new Posting("PAYMENT_OUT", money.today(),
                        MoneyService.money(paid), p, null, null, receiptId, null, mode, invoiceNo,
                        "Paid at purchase", null, "purchase:" + receiptId + ":paid"));
            }
        }
        jdbc.sql("update ai_drafts set status = 'CONFIRMED', result_id = ?, decided_by = ?, decided_at = ? where id = ?")
                .params(receiptId, ctx.userId(), Db.ts(now), draftId).update();
        audit.record(ctx.businessId(), ctx.userId(), "PURCHASE_CONFIRMED", "purchase", receiptId.toString(),
                Map.of("lines", lines.size(), "total", total.toPlainString()));
        return receipt(ctx, receiptId);
    }

    public List<ReceiptView> receipts(AccessContext ctx) {
        ctx.requireInventory("read");
        return jdbc.sql("select id from purchase_receipts where business_id = ? order by created_at desc limit 100")
                .param(ctx.businessId()).query(UUID.class).list().stream().map(id -> receipt(ctx, id)).toList();
    }

    public ReceiptView receipt(AccessContext ctx, UUID id) {
        ctx.requireInventory("read");
        List<ReceiptLineView> lines = jdbc.sql("""
                        select l.*, i.name as item_name from purchase_receipt_lines l join items i on i.id = l.item_id
                        where l.business_id = ? and l.receipt_id = ? order by l.line_no""")
                .params(ctx.businessId(), id)
                .query((rs, i) -> new ReceiptLineView(rs.getInt("line_no"), Db.uuid(rs, "item_id"), rs.getString("item_name"),
                        rs.getString("description"), plain(rs.getBigDecimal("quantity")), rs.getBigDecimal("unit_price"),
                        rs.getBigDecimal("line_total")))
                .list();
        boolean bill = jdbc.sql("select count(*) from money_entries where business_id = ? and purchase_receipt_id = ? and kind = 'BILL'")
                .params(ctx.businessId(), id).query(Integer.class).single() > 0;
        return jdbc.sql("select * from purchase_receipts where business_id = ? and id = ?").params(ctx.businessId(), id)
                .query((rs, i) -> new ReceiptView(Db.uuid(rs, "id"), rs.getString("supplier_name"),
                        rs.getString("supplier_gstin"), Db.uuid(rs, "party_record_id"), rs.getString("invoice_number"),
                        rs.getObject("invoice_date", LocalDate.class), rs.getBigDecimal("total"), Db.uuid(rs, "document_id"),
                        Db.uuid(rs, "draft_id"), lines, bill, Db.instant(rs, "created_at")))
                .optional().orElseThrow(() -> ApiException.notFound("Purchase"));
    }

    // ---------------------------------------------------------------- review

    /** Matches extracted lines to items and flags anything a person should double-check. */
    DraftView review(AccessContext ctx, UUID id, String status, UUID documentId, String provider, JsonNode x,
                     String note, UUID resultId, Instant createdAt) {
        List<String> warnings = new ArrayList<>();
        List<String> uncertain = new ArrayList<>();
        x.path("uncertain").forEach(u -> uncertain.add(truncate(u.asText(), 60)));
        List<Item> all = items.listItems(ctx.businessId());
        List<DraftLine> lines = new ArrayList<>();
        BigDecimal linesTotal = BigDecimal.ZERO;
        int n = 0;
        for (JsonNode l : x.path("lines")) {
            if (n++ >= 100) {
                break;
            }
            String description = truncate(l.path("description").asText(""), 200);
            BigDecimal qty = decimal(l.get("quantity"));
            BigDecimal price = decimal(l.get("unitPrice"));
            BigDecimal lineTotal = decimal(l.get("lineTotal"));
            if (lineTotal == null && qty != null && price != null) {
                lineTotal = MoneyService.money(qty.multiply(price));
            }
            if (lineTotal != null) {
                linesTotal = linesTotal.add(lineTotal);
            }
            String unit = l.hasNonNull("unit") ? truncate(l.path("unit").asText(), 40) : null;
            Match match = match(description, all);
            Item item = match.item();
            var line = inStockUnits(ctx, new DraftLine(description, qty, unit, price, lineTotal, item == null ? null : item.id(),
                    item == null ? null : item.name(), item == null ? null : item.sku(), item == null ? null : item.unit(), match.how()));
            if (qty != null && line.quantity() == null) {
                warnings.add("Line " + n + ": enter the quantity and price in " + item.unit() + ". The bill uses " + unit + ".");
            }
            if (line.quantity() == null) {
                uncertain.add("lines[" + (n - 1) + "].quantity");
            }
            lines.add(line);
        }
        String supplier = text(x, "supplierName", 160);
        String gstin = text(x, "supplierGstin", 15);
        if (gstin != null) {
            gstin = gstin.replaceAll("\\s", "").toUpperCase(Locale.ROOT);
            if (!Gst.validGstin(gstin)) {
                warnings.add("Supplier GSTIN '" + gstin + "' does not look valid — check it against the bill");
            }
        }
        String invoiceNo = text(x, "invoiceNumber", 60);
        LocalDate date = null;
        String rawDate = text(x, "invoiceDate", 10);
        if (rawDate != null) {
            try {
                date = LocalDate.parse(rawDate);
                if (date.isAfter(money.today().plusDays(1))) {
                    warnings.add("The bill date is in the future — check it");
                }
            } catch (DateTimeParseException e) {
                uncertain.add("invoiceDate");
            }
        }
        BigDecimal total = decimal(x.get("total"));
        linesTotal = MoneyService.money(linesTotal);
        if (total != null && !lines.isEmpty() && total.subtract(linesTotal).abs().compareTo(BigDecimal.ONE) > 0) {
            warnings.add("Lines add up to Rs " + linesTotal.toPlainString() + " but the bill total is Rs "
                    + MoneyService.money(total).toPlainString() + " (taxes, discounts or a misread line?)");
        }
        UUID partyRecordId = supplier == null ? null : findParty(ctx, supplier);
        if (supplier != null && invoiceNo != null) {
            String key = (partyRecordId != null ? "r:" + partyRecordId : MoneyService.nameParty(supplier).key())
                    + "|" + invoiceNo.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
            jdbc.sql("select created_at from purchase_receipts where business_id = ? and dedupe_key = ?")
                    .params(ctx.businessId(), truncate(key, 240)).query((rs, i) -> Db.instant(rs, "created_at")).optional()
                    .ifPresent(at -> warnings.add("This bill (" + invoiceNo + ") was already recorded"));
        }
        if (documentId != null && jdbc.sql("select count(*) from purchase_receipts where business_id = ? and document_id = ?")
                .params(ctx.businessId(), documentId).query(Integer.class).single() > 0) {
            warnings.add("This photo was already used for a recorded purchase");
        }
        return new DraftView(id, status, documentId, provider, supplier, gstin, partyRecordId, invoiceNo, date,
                total == null ? null : MoneyService.money(total), linesTotal, lines, uncertain, warnings, note, resultId,
                createdAt);
    }

    private record Match(Item item, String how) {
    }

    static Match match(String description, List<Item> all) {
        String d = normalize(description);
        if (d.isEmpty()) {
            return new Match(null, "none");
        }
        for (Item i : all) {
            if (normalize(i.sku()).equals(d) || (i.barcode() != null && i.barcode().equals(description.trim()))) {
                return new Match(i, "sku");
            }
        }
        for (Item i : all) {
            if (normalize(i.name()).equals(d)) {
                return new Match(i, "name");
            }
        }
        return all.stream()
                .filter(i -> {
                    String name = normalize(i.name());
                    return name.length() >= 3 && (d.contains(name) || name.contains(d) && d.length() >= 3);
                })
                .min(Comparator.comparingInt(i -> Math.abs(normalize(i.name()).length() - d.length())))
                .map(i -> new Match(i, "similar"))
                .orElse(new Match(null, "none"));
    }

    private UUID findParty(AccessContext ctx, String supplier) {
        if (!ctx.config().moduleEnabled("money")) {
            return null;
        }
        String wanted = normalize(supplier);
        for (String entityKey : ctx.config().money().partyEntities()) {
            EntityDef e = ctx.config().entity(entityKey).orElse(null);
            if (e == null) {
                continue;
            }
            Optional<UUID> hit = records.listByEntity(ctx.businessId(), entityKey).stream()
                    .filter(r -> normalize(RecordService.title(ctx.config(), e, r.data())).equals(wanted))
                    .map(r -> r.id()).findFirst();
            if (hit.isPresent()) {
                return hit.get();
            }
        }
        return null;
    }

    private static DraftLine inStockUnits(AccessContext ctx, DraftLine line) {
        String target = line.itemUnit();
        if (target == null || target.equals(line.unit())) return line;
        var factor = StockUnits.divisor(line.unit(), target, ctx.config().unit(target).map(u -> u.label()).orElse(target));
        var quantity = factor == null || line.quantity() == null ? null : line.quantity().divide(factor);
        var price = factor == null || line.unitPrice() == null ? null : line.unitPrice().multiply(factor);
        return new DraftLine(line.description(), quantity, target, price, line.lineTotal(),
                line.itemId(), line.itemName(), line.itemSku(), target, line.match());
    }

    private DraftView draftOf(AccessContext ctx, java.sql.ResultSet rs) throws java.sql.SQLException {
        try {
            DraftView stored = mapper.readValue(rs.getString("draft_json"), DraftView.class);
            return new DraftView(stored.id(), rs.getString("status"), stored.documentId(), stored.provider(),
                    stored.supplierName(), stored.supplierGstin(), stored.partyRecordId(), stored.invoiceNumber(),
                    stored.invoiceDate(), stored.total(), stored.linesTotal(), stored.lines().stream().map(l -> inStockUnits(ctx, l)).toList(), stored.uncertain(),
                    stored.warnings(), stored.note(), Db.uuid(rs, "result_id"), stored.createdAt());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Stored draft is corrupt", e);
        }
    }

    private static String normalize(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private static BigDecimal decimal(JsonNode n) {
        if (n == null || n.isNull()) {
            return null;
        }
        try {
            BigDecimal v = n.isNumber() ? n.decimalValue() : new BigDecimal(n.asText().replaceAll("[^0-9.\\-]", ""));
            return v.abs().compareTo(new BigDecimal("1000000000")) >= 0 ? null : v.setScale(Math.min(Math.max(v.scale(), 0), 6), RoundingMode.HALF_UP);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String text(JsonNode x, String field, int max) {
        JsonNode v = x.get(field);
        if (v == null || v.isNull() || v.asText().isBlank()) {
            return null;
        }
        return truncate(v.asText().strip(), max);
    }

    private static BigDecimal plain(BigDecimal v) {
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String truncate(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
