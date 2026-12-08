package com.kriyven.invoicing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kriyven.audit.AuditService;
import com.kriyven.business.AccessContext;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.config.model.BusinessConfig.FieldDef;
import com.kriyven.inventory.InventoryRepository;
import com.kriyven.inventory.InventoryRepository.Item;
import com.kriyven.inventory.InventoryService;
import com.kriyven.inventory.InventoryService.MoveInput;
import com.kriyven.inventory.StockUnits;
import com.kriyven.invoicing.BusinessProfileService.Profile;
import com.kriyven.messaging.OutboxService;
import com.kriyven.messaging.OutboxService.Channel;
import com.kriyven.money.MoneyService;
import com.kriyven.money.MoneyService.Party;
import com.kriyven.money.MoneyService.Posting;
import com.kriyven.records.RecordRepository;
import com.kriyven.records.RecordRow;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.Db;
import com.kriyven.shared.FieldIssue;
import com.kriyven.shared.KriyvenProperties;
import com.kriyven.shared.Secrets;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * GST tax invoices (or bills of supply for unregistered businesses). Numbers are sequential per financial year,
 * issued invoices are immutable (cancel and re-issue), and each invoice posts a receivable to the money ledger.
 * E-invoicing (IRN) and e-way bills are out of scope.
 */
@Service
public class InvoiceService {

    public record BuyerInput(UUID partyRecordId, String name, String gstin, String address, String phone, String email,
                             String stateCode) {
    }

    public record LineInput(UUID itemId, String description, String hsnSac, BigDecimal quantity, String unit,
                            BigDecimal unitPrice, BigDecimal discount, BigDecimal gstRate) {
    }

    public record InvoiceInput(BuyerInput buyer, LocalDate invoiceDate, LocalDate dueDate, UUID recordId, String notes,
                               boolean deductStock, List<LineInput> lines) {
    }

    public record Buyer(UUID partyRecordId, String name, String gstin, String address, String phone, String email,
                        String stateCode) {
    }

    public record LineView(int lineNo, UUID itemId, String description, String hsnSac, BigDecimal quantity, String unit,
                           BigDecimal unitPrice, BigDecimal discount, BigDecimal taxableValue, BigDecimal gstRate,
                           BigDecimal cgst, BigDecimal sgst, BigDecimal igst, BigDecimal lineTotal) {
    }

    public record InvoiceView(UUID id, String number, String title, String status, LocalDate invoiceDate,
                              LocalDate dueDate, JsonNode seller, Buyer buyer, String placeOfSupply, boolean intraState,
                              List<LineView> lines, BigDecimal taxableTotal, BigDecimal cgstTotal, BigDecimal sgstTotal,
                              BigDecimal igstTotal, BigDecimal roundOff, BigDecimal grandTotal, String amountInWords,
                              BigDecimal paid, BigDecimal balanceDue, String notes, String publicUrl,
                              String paymentLinkUrl, UUID recordId, Instant createdAt, Instant cancelledAt) {
    }

    public record InvoiceSummary(UUID id, String number, String status, LocalDate invoiceDate, LocalDate dueDate,
                                 String buyerName, BigDecimal grandTotal, BigDecimal paid, BigDecimal balanceDue) {
    }

    public record SendResult(List<String> queued, List<String> skipped) {
    }

    /** Internal row used by payments. */
    public record InvoiceRef(UUID id, UUID businessId, String number, String status, BigDecimal grandTotal,
                             String buyerName, String buyerPhone, String buyerEmail, String paymentLinkId,
                             String paymentLinkUrl, UUID partyRecordId, String partyKey) {
    }

    private static final Pattern HSN = Pattern.compile("^[0-9]{4,8}$");

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final BusinessProfileService profiles;
    private final MoneyService money;
    private final InventoryService inventory;
    private final InventoryRepository items;
    private final RecordRepository records;
    private final OutboxService outbox;
    private final AuditService audit;
    private final Secrets secrets;
    private final KriyvenProperties properties;
    private final Clock clock;

    public InvoiceService(JdbcClient jdbc, ObjectMapper mapper, BusinessProfileService profiles, MoneyService money,
                          InventoryService inventory, InventoryRepository items, RecordRepository records,
                          OutboxService outbox, AuditService audit, Secrets secrets, KriyvenProperties properties,
                          Clock clock) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.profiles = profiles;
        this.money = money;
        this.inventory = inventory;
        this.items = items;
        this.records = records;
        this.outbox = outbox;
        this.audit = audit;
        this.secrets = secrets;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public InvoiceView create(AccessContext ctx, InvoiceInput in, String idempotencyKey) {
        ctx.requireMoney("invoice");
        String key = idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey.trim();
        if (key != null) {
            Optional<UUID> existing = jdbc.sql("select id from invoices where business_id = ? and idempotency_key = ?")
                    .params(ctx.businessId(), key).query(UUID.class).optional();
            if (existing.isPresent()) {
                return view(ctx.businessId(), existing.get());
            }
        }
        Profile seller = profiles.get(ctx.businessId());
        List<FieldIssue> errors = new ArrayList<>();
        LocalDate today = money.today();
        LocalDate date = in.invoiceDate() == null ? today : in.invoiceDate();
        if (date.isAfter(today.plusDays(1)) || date.isBefore(today.minusYears(2))) {
            errors.add(new FieldIssue("invoiceDate", "must be within the last 2 years and not in the future"));
        }
        if (in.dueDate() != null && in.dueDate().isBefore(date)) {
            errors.add(new FieldIssue("dueDate", "must not be before the invoice date"));
        }
        if (in.notes() != null && in.notes().length() > 500) {
            errors.add(new FieldIssue("notes", "must be at most 500 characters"));
        }
        if (in.recordId() != null && records.find(ctx.businessId(), in.recordId()).isEmpty()) {
            errors.add(new FieldIssue("recordId", "record was not found"));
        }
        Buyer buyer = buyer(ctx, in.buyer(), errors);
        List<LineInput> lines = in.lines() == null ? List.of() : in.lines();
        if (lines.isEmpty() || lines.size() > 100) {
            errors.add(new FieldIssue("lines", "must have 1 to 100 lines"));
        }
        List<LineInput> resolved = new ArrayList<>();
        for (int n = 0; n < lines.size(); n++) {
            resolved.add(line(ctx, lines.get(n), "lines[" + n + "]", seller, in.deductStock(), errors));
        }
        if (in.deductStock() && resolved.stream().anyMatch(l -> l.itemId() != null)) {
            ctx.requireInventory("move");
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        String placeOfSupply = buyer.stateCode() != null ? buyer.stateCode() : seller.stateCode();
        boolean intraState = seller.stateCode() == null || placeOfSupply == null || seller.stateCode().equals(placeOfSupply);
        Gst.Totals totals = Gst.calculate(resolved.stream()
                .map(l -> new Gst.LineInput(l.quantity(), l.unitPrice(), l.discount(), l.gstRate())).toList(), intraState);

        UUID id = UUID.randomUUID();
        String number = nextNumber(ctx.businessId(), seller.invoicePrefix(), date);
        Instant now = clock.instant();
        Party party = buyer.partyRecordId() != null ? money.resolveParty(ctx, buyer.partyRecordId(), null)
                : MoneyService.nameParty(buyer.name());
        try {
            jdbc.sql("""
                            insert into invoices (id, business_id, number, status, invoice_date, due_date, seller_json,
                                buyer_name, buyer_gstin, buyer_address, buyer_phone, buyer_email, buyer_state_code,
                                place_of_supply, party_record_id, record_id, taxable_total, cgst_total, sgst_total,
                                igst_total, round_off, grand_total, notes, public_token_hash, idempotency_key,
                                created_by, created_at)
                            values (?, ?, ?, 'ISSUED', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(id, ctx.businessId(), number, date, in.dueDate(), Db.json(mapper, mapper.valueToTree(seller)),
                            buyer.name(), buyer.gstin(), buyer.address(), buyer.phone(), buyer.email(),
                            buyer.stateCode(), placeOfSupply, buyer.partyRecordId(), in.recordId(), totals.taxable(),
                            totals.cgst(), totals.sgst(), totals.igst(), totals.roundOff(), totals.grandTotal(),
                            blank(in.notes()), Secrets.sha256Hex(publicToken(id)), key, ctx.userId(), Db.ts(now))
                    .update();
        } catch (DuplicateKeyException race) {
            throw ApiException.conflict("This invoice is already being created; retry");
        }
        for (int n = 0; n < resolved.size(); n++) {
            LineInput l = resolved.get(n);
            Gst.LineAmounts a = totals.lines().get(n);
            UUID movementId = null;
            if (in.deductStock() && l.itemId() != null) {
                movementId = inventory.move(ctx, new MoveInput(l.itemId(), "ISSUE", l.quantity(), "Invoice " + number,
                        in.recordId()), "invoice:" + id + ":line:" + (n + 1)).movement().id();
            }
            jdbc.sql("""
                            insert into invoice_lines (id, invoice_id, line_no, item_id, description, hsn_sac, quantity, unit,
                                unit_price, discount, taxable_value, gst_rate, cgst, sgst, igst, line_total, movement_id)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(UUID.randomUUID(), id, n + 1, l.itemId(), l.description(), l.hsnSac(), l.quantity(), l.unit(),
                            Gst.money(l.unitPrice()), Gst.money(l.discount()), a.taxable(), l.gstRate(), a.cgst(),
                            a.sgst(), a.igst(), a.total(), movementId)
                    .update();
        }
        if (totals.grandTotal().signum() > 0) {
            money.post(ctx.businessId(), ctx.userId(), new Posting("INVOICE", date, totals.grandTotal(), party,
                    in.recordId(), id, null, null, null, number, null, null, "invoice:" + id));
        }
        audit.record(ctx.businessId(), ctx.userId(), "INVOICE_ISSUED", "invoice", id.toString(),
                Map.of("number", number, "total", totals.grandTotal().toPlainString()));
        return view(ctx.businessId(), id);
    }

    public List<InvoiceSummary> list(AccessContext ctx, String status, String q) {
        ctx.requireMoney("read");
        StringBuilder sql = new StringBuilder("""
                select i.id, i.number, i.status, i.invoice_date, i.due_date, i.buyer_name, i.grand_total,
                  coalesce((select sum(m.amount) from money_entries m where m.business_id = i.business_id
                            and m.invoice_id = i.id and m.kind = 'PAYMENT_IN' and m.voided = false), 0) as paid
                from invoices i where i.business_id = :b""");
        boolean byStatus = status != null && !status.isBlank();
        boolean byText = q != null && !q.isBlank();
        if (byStatus) {
            sql.append(" and i.status = :status");
        }
        if (byText) {
            sql.append(" and (lower(i.number) like :q or lower(i.buyer_name) like :q)");
        }
        sql.append(" order by i.invoice_date desc, i.number desc limit 300");
        var spec = jdbc.sql(sql.toString()).param("b", ctx.businessId());
        if (byStatus) {
            spec = spec.param("status", status.trim().toUpperCase(Locale.ROOT));
        }
        if (byText) {
            spec = spec.param("q", "%" + q.trim().toLowerCase(Locale.ROOT) + "%");
        }
        return spec
                .query((rs, i) -> {
                    BigDecimal total = rs.getBigDecimal("grand_total");
                    BigDecimal paid = MoneyService.money(rs.getBigDecimal("paid"));
                    boolean cancelled = "CANCELLED".equals(rs.getString("status"));
                    return new InvoiceSummary(Db.uuid(rs, "id"), rs.getString("number"), rs.getString("status"),
                            rs.getObject("invoice_date", LocalDate.class), rs.getObject("due_date", LocalDate.class),
                            rs.getString("buyer_name"), total, paid,
                            cancelled ? BigDecimal.ZERO.setScale(2) : MoneyService.money(total.subtract(paid)));
                })
                .list();
    }

    public InvoiceView get(AccessContext ctx, UUID id) {
        ctx.requireMoney("read");
        return view(ctx.businessId(), id);
    }

    @Transactional
    public InvoiceView cancel(AccessContext ctx, UUID id, String reason) {
        ctx.requireMoney("invoice");
        String status = jdbc.sql("select status from invoices where business_id = ? and id = ? for update")
                .params(ctx.businessId(), id).query(String.class).optional()
                .orElseThrow(() -> ApiException.notFound("Invoice"));
        if ("CANCELLED".equals(status)) {
            return view(ctx.businessId(), id);
        }
        if (reason == null || reason.isBlank() || reason.length() > 300) {
            throw ApiException.validation("reason", "is required (max 300 characters)");
        }
        jdbc.sql("update invoices set status = 'CANCELLED', cancelled_by = ?, cancelled_at = ? where business_id = ? and id = ?")
                .params(ctx.userId(), Db.ts(clock.instant()), ctx.businessId(), id).update();
        money.byInvoice(ctx.businessId(), id).stream()
                .filter(e -> "INVOICE".equals(e.kind()) && !e.voided())
                .forEach(e -> money.markVoided(ctx.businessId(), e.id(), ctx.userId(), "Invoice cancelled: " + reason.strip()));
        String number = jdbc.sql("select number from invoices where id = ?").param(id).query(String.class).single();
        jdbc.sql("select line_no, item_id, quantity from invoice_lines where invoice_id = ? and movement_id is not null order by line_no")
                .param(id)
                .query((rs, i) -> new Object[]{rs.getInt("line_no"), Db.uuid(rs, "item_id"), rs.getBigDecimal("quantity")})
                .list()
                .forEach(row -> inventory.move(ctx, new MoveInput((UUID) row[1], "RECEIPT", (BigDecimal) row[2],
                        "Invoice " + number + " cancelled", null), "invoice:" + id + ":cancel:" + row[0]));
        audit.record(ctx.businessId(), ctx.userId(), "INVOICE_CANCELLED", "invoice", id.toString(),
                Map.of("number", number, "reason", reason.strip()));
        return view(ctx.businessId(), id);
    }

    /** Queues the invoice link to the buyer by email, SMS and/or WhatsApp (delivered by the outbox). */
    @Transactional
    public SendResult send(AccessContext ctx, UUID id, List<String> channels, String phone, String email) {
        ctx.requireMoney("invoice");
        InvoiceView inv = view(ctx.businessId(), id);
        if ("CANCELLED".equals(inv.status())) {
            throw ApiException.unprocessable("INVOICE_CANCELLED", "A cancelled invoice cannot be sent");
        }
        String sellerName = inv.seller().path("legalName").asText(inv.seller().path("businessName").asText(""));
        if (sellerName.isBlank()) {
            sellerName = inv.seller().path("businessName").asText("");
        }
        String body = sellerName + ": " + inv.title() + " " + inv.number() + " for Rs " + inv.grandTotal().toPlainString()
                + (inv.balanceDue().signum() > 0 && inv.balanceDue().compareTo(inv.grandTotal()) != 0
                ? " (due Rs " + inv.balanceDue().toPlainString() + ")" : "")
                + ". View" + (inv.paymentLinkUrl() != null ? " and pay" : "") + ": " + inv.publicUrl();
        String toPhone = phone != null && !phone.isBlank() ? phone : inv.buyer().phone();
        String toEmail = email != null && !email.isBlank() ? email : inv.buyer().email();
        List<String> queued = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (String raw : channels == null ? List.<String>of() : channels) {
            String ch = raw.toLowerCase(Locale.ROOT);
            UUID msg = switch (ch) {
                case "email" -> outbox.enqueue(ctx.businessId(), Channel.EMAIL, toEmail,
                        inv.title() + " " + inv.number() + " from " + sellerName, body);
                case "sms" -> outbox.enqueue(ctx.businessId(), Channel.SMS, toPhone, null, body);
                case "whatsapp" -> outbox.enqueue(ctx.businessId(), Channel.WHATSAPP, toPhone, null, body);
                default -> throw ApiException.validation("channels", "must be email, sms or whatsapp");
            };
            (msg == null ? skipped : queued).add(ch);
        }
        if (queued.isEmpty()) {
            throw ApiException.unprocessable("NO_RECIPIENT", "Add the buyer's phone number or email address to send this invoice");
        }
        audit.record(ctx.businessId(), ctx.userId(), "INVOICE_SENT", "invoice", id.toString(), Map.of("channels", queued));
        return new SendResult(queued, skipped);
    }

    public InvoiceView publicView(String token) {
        if (token == null || token.length() != 32) {
            throw ApiException.notFound("Invoice");
        }
        var row = jdbc.sql("select business_id, id from invoices where public_token_hash = ?")
                .param(Secrets.sha256Hex(token))
                .query((rs, i) -> new UUID[]{Db.uuid(rs, "business_id"), Db.uuid(rs, "id")})
                .optional().orElseThrow(() -> ApiException.notFound("Invoice"));
        InvoiceView v = view(row[0], row[1]);
        Buyer b = v.buyer();
        return new InvoiceView(v.id(), v.number(), v.title(), v.status(), v.invoiceDate(), v.dueDate(), v.seller(),
                new Buyer(null, b.name(), b.gstin(), b.address(), null, null, b.stateCode()), v.placeOfSupply(),
                v.intraState(), v.lines(), v.taxableTotal(), v.cgstTotal(), v.sgstTotal(), v.igstTotal(), v.roundOff(),
                v.grandTotal(), v.amountInWords(), v.paid(), v.balanceDue(), v.notes(), v.publicUrl(),
                v.paymentLinkUrl(), null, v.createdAt(), v.cancelledAt());
    }

    public Optional<InvoiceRef> ref(UUID businessId, UUID id) {
        return jdbc.sql("select * from invoices where business_id = ? and id = ?").params(businessId, id)
                .query((rs, i) -> refOf(rs)).optional();
    }

    public Optional<InvoiceRef> refByPaymentLink(String linkId, boolean forUpdate) {
        return jdbc.sql("select * from invoices where payment_link_id = ?" + (forUpdate ? " for update" : "")).param(linkId)
                .query((rs, i) -> refOf(rs)).optional();
    }

    public void attachPaymentLink(UUID businessId, UUID id, String linkId, String url) {
        jdbc.sql("update invoices set payment_link_id = ?, payment_link_url = ? where business_id = ? and id = ?")
                .params(linkId, url, businessId, id).update();
    }

    public String publicUrl(UUID id) {
        return properties.app().baseUrl() + "/i/" + publicToken(id);
    }

    // ---------------------------------------------------------------- internals

    private InvoiceRef refOf(java.sql.ResultSet rs) throws java.sql.SQLException {
        UUID party = Db.uuid(rs, "party_record_id");
        return new InvoiceRef(Db.uuid(rs, "id"), Db.uuid(rs, "business_id"), rs.getString("number"),
                rs.getString("status"), rs.getBigDecimal("grand_total"), rs.getString("buyer_name"),
                rs.getString("buyer_phone"), rs.getString("buyer_email"), rs.getString("payment_link_id"),
                rs.getString("payment_link_url"), party,
                party != null ? "r:" + party : MoneyService.nameParty(rs.getString("buyer_name")).key());
    }

    private String publicToken(UUID id) {
        return secrets.linkToken("invoice", id.toString());
    }

    private Buyer buyer(AccessContext ctx, BuyerInput in, List<FieldIssue> errors) {
        if (in == null) {
            errors.add(new FieldIssue("buyer", "is required"));
            return new Buyer(null, "", null, null, null, null, null);
        }
        String name = blank(in.name());
        String phone = blank(in.phone());
        String email = blank(in.email());
        String address = blank(in.address());
        if (in.partyRecordId() != null) {
            try {
                Party party = money.resolveParty(ctx, in.partyRecordId(), null);
                RecordRow row = records.find(ctx.businessId(), in.partyRecordId()).orElseThrow();
                EntityDef entity = ctx.config().entity(row.entityKey()).orElseThrow();
                name = name == null ? party.name() : name;
                for (FieldDef f : entity.fields()) {
                    String value = row.data().path(f.key()).asText(null);
                    if (value == null || !ctx.canSee(f)) {
                        continue;
                    }
                    if ("phone".equals(f.type()) && phone == null) {
                        phone = value;
                    } else if ("email".equals(f.type()) && email == null) {
                        email = value;
                    } else if ("address".equalsIgnoreCase(f.key()) && address == null) {
                        address = value;
                    }
                }
            } catch (ApiException e) {
                errors.add(new FieldIssue("buyer.partyRecordId", e.errors().isEmpty() ? e.getMessage() : e.errors().get(0).message()));
            }
        }
        if (name == null || name.length() > 160) {
            errors.add(new FieldIssue("buyer.name", "is required (max 160 characters)"));
        }
        String gstin = blank(in.gstin()) == null ? null : in.gstin().trim().toUpperCase(Locale.ROOT);
        if (gstin != null && !Gst.validGstin(gstin)) {
            errors.add(new FieldIssue("buyer.gstin", "is not a valid GSTIN"));
        }
        String state = gstin != null ? gstin.substring(0, 2) : blank(in.stateCode());
        if (state != null && !Gst.validStateCode(state)) {
            errors.add(new FieldIssue("buyer.stateCode", "must be a 2-digit GST state code"));
        }
        if (phone != null && OutboxService.normalizePhone(phone) == null) {
            errors.add(new FieldIssue("buyer.phone", "is not a valid phone number"));
        }
        if (email != null && OutboxService.normalizeEmail(email) == null) {
            errors.add(new FieldIssue("buyer.email", "is not a valid email address"));
        }
        if (address != null && address.length() > 500) {
            address = address.substring(0, 500);
        }
        return new Buyer(in.partyRecordId(), name == null ? "" : name, gstin, address, phone, email, state);
    }

    private LineInput line(AccessContext ctx, LineInput l, String p, Profile seller, boolean deductStock,
                           List<FieldIssue> errors) {
        Item item = null;
        if (l.itemId() != null) {
            item = items.findItem(ctx.businessId(), l.itemId()).orElse(null);
            if (item == null) {
                errors.add(new FieldIssue(p + ".itemId", "item was not found"));
            }
        }
        String description = blank(l.description()) != null ? l.description().strip() : item != null ? item.name() : null;
        if (description == null || description.length() > 200) {
            errors.add(new FieldIssue(p + ".description", "is required (max 200 characters)"));
        }
        String hsn = blank(l.hsnSac());
        if (hsn != null && !HSN.matcher(hsn).matches()) {
            errors.add(new FieldIssue(p + ".hsnSac", "must be 4 to 8 digits"));
        }
        BigDecimal qty = l.quantity();
        if (qty == null || qty.signum() <= 0 || qty.stripTrailingZeros().scale() > 6) {
            errors.add(new FieldIssue(p + ".quantity", "must be positive with at most 6 decimals"));
            qty = BigDecimal.ONE;
        }
        BigDecimal price = l.unitPrice();
        if (price == null || price.signum() < 0 || price.stripTrailingZeros().scale() > 2) {
            errors.add(new FieldIssue(p + ".unitPrice", "must be zero or more with at most 2 decimals"));
            price = BigDecimal.ZERO;
        }
        BigDecimal discount = l.discount() == null ? BigDecimal.ZERO : l.discount();
        if (discount.signum() < 0 || discount.compareTo(qty.multiply(price)) > 0) {
            errors.add(new FieldIssue(p + ".discount", "must be between 0 and the line amount"));
            discount = BigDecimal.ZERO;
        }
        BigDecimal rate = l.gstRate() == null ? BigDecimal.ZERO : l.gstRate();
        if (!Gst.allowedRate(rate)) {
            errors.add(new FieldIssue(p + ".gstRate", "must be one of 0, 0.1, 0.25, 1.5, 3, 5, 12, 18, 28 or 40"));
            rate = BigDecimal.ZERO;
        } else if (rate.signum() > 0 && !seller.gstRegistered()) {
            errors.add(new FieldIssue(p + ".gstRate", "GST can only be charged after adding your GSTIN in the business profile"));
        }
        String unit = blank(l.unit()) != null ? l.unit().strip() : item != null ? item.unit() : null;
        if (unit != null && unit.length() > 40) {
            errors.add(new FieldIssue(p + ".unit", "must be at most 40 characters"));
        } else if (item != null && deductStock) {
            String stock = item.unit();
            var factor = StockUnits.divisor(unit, stock, ctx.config().unit(stock).map(u -> u.label()).orElse(stock));
            if (!BigDecimal.ONE.equals(factor)) {
                errors.add(new FieldIssue(p + ".unit", "enter the quantity and price in " + stock + " to deduct stock"));
            }
        }
        return new LineInput(l.itemId(), description, hsn, qty, unit, price, discount, rate);
    }

    private String nextNumber(UUID businessId, String prefix, LocalDate date) {
        String fy = Gst.financialYear(date);
        Optional<Integer> next = jdbc.sql("select next_seq from invoice_counters where business_id = ? and fy = ? for update")
                .params(businessId, fy).query(Integer.class).optional();
        int seq;
        if (next.isEmpty()) {
            try {
                jdbc.sql("insert into invoice_counters (business_id, fy, next_seq) values (?, ?, 2)").params(businessId, fy).update();
            } catch (DuplicateKeyException race) {
                throw ApiException.conflict("Another invoice is being numbered; retry");
            }
            seq = 1;
        } else {
            seq = next.get();
            jdbc.sql("update invoice_counters set next_seq = ? where business_id = ? and fy = ?")
                    .params(seq + 1, businessId, fy).update();
        }
        return (prefix == null ? "INV" : prefix) + "/" + fy + "/" + String.format("%04d", seq);
    }

    private InvoiceView view(UUID businessId, UUID id) {
        List<LineView> lines = jdbc.sql("select * from invoice_lines where invoice_id = ? order by line_no").param(id)
                .query((rs, i) -> new LineView(rs.getInt("line_no"), Db.uuid(rs, "item_id"), rs.getString("description"),
                        rs.getString("hsn_sac"), plain(rs.getBigDecimal("quantity")), rs.getString("unit"),
                        rs.getBigDecimal("unit_price"), rs.getBigDecimal("discount"), rs.getBigDecimal("taxable_value"),
                        plain(rs.getBigDecimal("gst_rate")), rs.getBigDecimal("cgst"), rs.getBigDecimal("sgst"),
                        rs.getBigDecimal("igst"), rs.getBigDecimal("line_total")))
                .list();
        BigDecimal paid = money.paidAgainstInvoice(businessId, id);
        return jdbc.sql("select * from invoices where business_id = ? and id = ?").params(businessId, id)
                .query((rs, i) -> {
                    JsonNode seller = Db.object(mapper, rs.getString("seller_json"));
                    BigDecimal total = rs.getBigDecimal("grand_total");
                    String status = rs.getString("status");
                    String pos = rs.getString("place_of_supply");
                    String sellerState = seller.path("stateCode").asText(null);
                    return new InvoiceView(Db.uuid(rs, "id"), rs.getString("number"),
                            seller.path("gstin").isTextual() ? "Tax Invoice" : "Bill of Supply", status,
                            rs.getObject("invoice_date", LocalDate.class), rs.getObject("due_date", LocalDate.class), seller,
                            new Buyer(Db.uuid(rs, "party_record_id"), rs.getString("buyer_name"), rs.getString("buyer_gstin"),
                                    rs.getString("buyer_address"), rs.getString("buyer_phone"), rs.getString("buyer_email"),
                                    rs.getString("buyer_state_code")),
                            pos, sellerState == null || pos == null || sellerState.equals(pos), lines,
                            rs.getBigDecimal("taxable_total"), rs.getBigDecimal("cgst_total"), rs.getBigDecimal("sgst_total"),
                            rs.getBigDecimal("igst_total"), rs.getBigDecimal("round_off"), total, Gst.amountInWords(total),
                            paid, "CANCELLED".equals(status) ? BigDecimal.ZERO.setScale(2) : MoneyService.money(total.subtract(paid)),
                            rs.getString("notes"), publicUrl(id), rs.getString("payment_link_url"), Db.uuid(rs, "record_id"),
                            Db.instant(rs, "created_at"), Db.instant(rs, "cancelled_at"));
                })
                .optional().orElseThrow(() -> ApiException.notFound("Invoice"));
    }

    private static BigDecimal plain(BigDecimal v) {
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
