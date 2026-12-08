package com.kriyven.money;

import com.kriyven.audit.AuditService;
import com.kriyven.business.AccessContext;
import com.kriyven.config.FieldValues;
import com.kriyven.config.model.BusinessConfig.CategoryDef;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.records.DerivedValues;
import com.kriyven.records.RecordRepository;
import com.kriyven.records.RecordRow;
import com.kriyven.records.RecordService;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.Db;
import com.kriyven.shared.FieldIssue;
import com.kriyven.workflow.WorkflowRules;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Money ledger: income, expenses, payments in/out, invoices (receivables) and bills (payables).
 * Entries are immutable. Party balances include outstanding work and reconcile linked ledger entries.
 */
@Service
public class MoneyService {

    public static final Set<String> MANUAL_KINDS = Set.of("INCOME", "EXPENSE", "PAYMENT_IN", "PAYMENT_OUT", "BILL");
    public static final Set<String> MODES = Set.of("cash", "upi", "bank", "card", "cheque", "online", "other");

    public record Entry(UUID id, String kind, LocalDate date, BigDecimal amount, UUID partyRecordId, String partyName,
                        String partyKey, UUID recordId, UUID invoiceId, UUID purchaseReceiptId, String category,
                        String mode, String reference, String notes, String externalRef, boolean voided,
                        String voidReason, UUID createdBy, Instant createdAt) {
    }

    public record EntryInput(String kind, LocalDate date, BigDecimal amount, UUID partyRecordId, String partyName,
                             UUID recordId, UUID invoiceId, String category, String mode, String reference,
                             String notes) {
    }

    /** Internal posting from invoices, purchases and payment webhooks. */
    public record Posting(String kind, LocalDate date, BigDecimal amount, Party party, UUID recordId, UUID invoiceId,
                          UUID purchaseReceiptId, String category, String mode, String reference, String notes,
                          String externalRef, String idempotencyKey) {
    }

    public record Party(UUID recordId, String name, String key) {
    }

    public record PartyBalance(String partyKey, UUID partyRecordId, String partyName, BigDecimal invoiced,
                               BigDecimal received, BigDecimal billed, BigDecimal paid, BigDecimal receivable,
                               BigDecimal payable) {
    }

    public record Summary(LocalDate from, LocalDate to, BigDecimal cashIn, BigDecimal cashOut, BigDecimal net,
                          BigDecimal income, BigDecimal expenses, BigDecimal invoiced, BigDecimal billed,
                          Map<String, BigDecimal> expensesByCategory, Map<String, BigDecimal> incomeByCategory,
                          BigDecimal totalReceivable, BigDecimal totalPayable, BigDecimal jobPaymentsIn) {
    }

    private static final RowMapper<Entry> MAPPER = (rs, i) -> new Entry(Db.uuid(rs, "id"), rs.getString("kind"),
            rs.getObject("entry_date", LocalDate.class), rs.getBigDecimal("amount"), Db.uuid(rs, "party_record_id"),
            rs.getString("party_name"), rs.getString("party_key"), Db.uuid(rs, "record_id"), Db.uuid(rs, "invoice_id"),
            Db.uuid(rs, "purchase_receipt_id"), rs.getString("category"), rs.getString("mode"), rs.getString("reference"),
            rs.getString("notes"), rs.getString("external_ref"), rs.getBoolean("voided"), rs.getString("void_reason"),
            Db.uuid(rs, "created_by"), Db.instant(rs, "created_at"));

    private final JdbcClient jdbc;
    private final RecordRepository records;
    private final DerivedValues derived;
    private final AuditService audit;
    private final Clock clock;

    public MoneyService(JdbcClient jdbc, RecordRepository records, DerivedValues derived, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.records = records;
        this.derived = derived;
        this.audit = audit;
        this.clock = clock;
    }

    public LocalDate today() {
        return LocalDate.now(clock.withZone(Db.BUSINESS_ZONE));
    }

    @Transactional
    public Entry create(AccessContext ctx, EntryInput in, String idempotencyKey) {
        ctx.requireMoney("record");
        String key = idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey.trim();
        if (key != null && key.length() > 100) {
            throw ApiException.validation("Idempotency-Key", "must be at most 100 characters");
        }
        if (key != null) {
            Optional<Entry> existing = findByKey(ctx.businessId(), key);
            if (existing.isPresent()) {
                return existing.get();
            }
        }
        String kind = in.kind() == null ? "" : in.kind().trim().toUpperCase(Locale.ROOT);
        List<FieldIssue> errors = new ArrayList<>();
        if (!MANUAL_KINDS.contains(kind)) {
            errors.add(new FieldIssue("kind", "must be one of " + MANUAL_KINDS + " (invoices are created from Invoices)"));
        }
        BigDecimal amount = amount(in.amount(), errors);
        String mode = in.mode() == null || in.mode().isBlank() ? null : in.mode().trim().toLowerCase(Locale.ROOT);
        if (mode != null && !MODES.contains(mode)) {
            errors.add(new FieldIssue("mode", "must be one of " + MODES));
        }
        String category = in.category() == null || in.category().isBlank() ? null : in.category().trim();
        if (category != null) {
            List<CategoryDef> allowed = "INCOME".equals(kind) ? ctx.config().money().incomeCategories()
                    : ctx.config().money().expenseCategories();
            if (allowed.stream().noneMatch(c -> c.code().equals(category))) {
                errors.add(new FieldIssue("category", "must be one of the configured "
                        + ("INCOME".equals(kind) ? "income" : "expense") + " categories"));
            }
        }
        LocalDate date = in.date() == null ? today() : in.date();
        if (date.isAfter(today().plusDays(1)) || date.isBefore(today().minusYears(5))) {
            errors.add(new FieldIssue("date", "must be within the last 5 years and not in the future"));
        }
        checkLength("reference", in.reference(), 100, errors);
        checkLength("notes", in.notes(), 500, errors);
        Party party = null;
        try {
            party = resolveParty(ctx, in.partyRecordId(), in.partyName());
        } catch (ApiException e) {
            errors.addAll(e.errors());
        }
        if (Set.of("PAYMENT_IN", "PAYMENT_OUT", "BILL").contains(kind) && party == null) {
            errors.add(new FieldIssue("party", "is required for payments and bills"));
        }
        if (in.recordId() != null && records.find(ctx.businessId(), in.recordId()).isEmpty()) {
            errors.add(new FieldIssue("recordId", "record was not found"));
        }
        if (in.invoiceId() != null) {
            if (!"PAYMENT_IN".equals(kind)) {
                errors.add(new FieldIssue("invoiceId", "only payments received can be linked to an invoice"));
            } else {
                var total = jdbc.sql("select grand_total from invoices where business_id = ? and id = ? and status = 'ISSUED' for update")
                        .params(ctx.businessId(), in.invoiceId()).query(BigDecimal.class).optional();
                if (key != null) {
                    var replay = findByKey(ctx.businessId(), key);
                    if (replay.isPresent()) return replay.get();
                }
                if (total.isEmpty()) {
                    errors.add(new FieldIssue("invoiceId", "invoice was not found or is cancelled"));
                } else if (amount.compareTo(total.get().subtract(paidAgainstInvoice(ctx.businessId(), in.invoiceId()))) > 0) {
                    errors.add(new FieldIssue("amount", "exceeds the outstanding invoice balance"));
                }
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        String source = null;
        if (in.recordId() != null && in.invoiceId() == null && Set.of("PAYMENT_IN", "PAYMENT_OUT").contains(kind)) {
            var row = records.findForUpdate(ctx.businessId(), in.recordId()).orElseThrow(() -> ApiException.notFound("Record"));
            var entity = ctx.entity(row.entityKey(), "read");
            if (key != null) {
                var replay = findByKey(ctx.businessId(), key);
                if (replay.isPresent()) return replay.get();
            }
            var mapping = WorkflowRules.payment(entity);
            if (mapping != null && kind.equals(mapping.outgoing() ? "PAYMENT_OUT" : "PAYMENT_IN")) {
                var field = entity.field(mapping.received()).orElseThrow();
                if (field.rollup() != null) {
                    throw ApiException.validation("recordId", "record this payment through " + field.rollup().entity());
                }
                changePaid(ctx, row, field.key(), amount);
                source = "work:" + field.key() + ":" + UUID.randomUUID();
            }
        }
        Entry entry = post(ctx.businessId(), ctx.userId(), new Posting(kind, date, amount, party, in.recordId(),
                in.invoiceId(), null, category, mode, blankToNull(in.reference()), blankToNull(in.notes()), source, key));
        audit.record(ctx.businessId(), ctx.userId(), "MONEY_RECORDED", "money", entry.id().toString(),
                Map.of("kind", kind, "amount", amount.toPlainString()));
        return entry;
    }

    private void changePaid(AccessContext ctx, RecordRow row, String key, BigDecimal delta) {
        var entity = ctx.entity(row.entityKey(), "update");
        var field = entity.field(key).filter(f -> "money".equals(f.type()) && ctx.canSee(f))
                .orElseThrow(() -> ApiException.forbidden("Payment field is not editable"));
        var data = row.data().deepCopy();
        var current = FieldValues.decimal(data.get(key));
        var next = (current == null ? BigDecimal.ZERO : current).add(delta);
        var checked = FieldValues.check(field, data.numberNode(next));
        if (checked.failed()) throw ApiException.validation(key, checked.error());
        data.set(key, checked.value());
        if (!records.update(ctx.businessId(), row.id(), row.version(), row.stage(), data, ctx.userId(), clock.instant())) {
            throw ApiException.conflict("Record changed during payment");
        }
        audit.record(ctx.businessId(), ctx.userId(), "RECORD_UPDATED", "record", row.id().toString(),
                Map.of("field", key, "paymentChange", delta));
    }

    /** Low-level insert used by other modules (already authorized). Returns the existing entry for a repeated key. */
    public Entry post(UUID businessId, UUID actor, Posting p) {
        if (p.idempotencyKey() != null) {
            Optional<Entry> existing = findByKey(businessId, p.idempotencyKey());
            if (existing.isPresent()) {
                return existing.get();
            }
        }
        if (p.externalRef() != null) {
            Optional<Entry> existing = jdbc.sql("select * from money_entries where business_id = ? and external_ref = ?")
                    .params(businessId, p.externalRef()).query(MAPPER).optional();
            if (existing.isPresent()) {
                return existing.get();
            }
        }
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        Party party = p.party();
        try {
            jdbc.sql("""
                            insert into money_entries (id, business_id, kind, entry_date, amount, party_record_id, party_name,
                                party_key, record_id, invoice_id, purchase_receipt_id, category, mode, reference, notes,
                                external_ref, idempotency_key, voided, created_by, created_at)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, false, ?, ?)""")
                    .params(id, businessId, p.kind(), p.date(), p.amount(), party == null ? null : party.recordId(),
                            party == null ? null : party.name(), party == null ? null : party.key(), p.recordId(),
                            p.invoiceId(), p.purchaseReceiptId(), p.category(), p.mode(), p.reference(), p.notes(),
                            p.externalRef(), p.idempotencyKey(), actor, Db.ts(now))
                    .update();
        } catch (DuplicateKeyException race) {
            throw ApiException.conflict("This entry is already being recorded; retry");
        }
        return get(businessId, id);
    }

    @Transactional
    public Entry voidEntry(AccessContext ctx, UUID id, String reason) {
        ctx.requireMoney("record");
        Entry entry = jdbc.sql("select * from money_entries where business_id = ? and id = ? for update")
                .params(ctx.businessId(), id).query(MAPPER).optional().orElseThrow(() -> ApiException.notFound("Entry"));
        if (entry.voided()) {
            return entry;
        }
        if ("INVOICE".equals(entry.kind())) {
            throw ApiException.unprocessable("CANCEL_INVOICE", "Cancel the invoice instead of voiding its ledger entry");
        }
        if (reason == null || reason.isBlank() || reason.length() > 300) {
            throw ApiException.validation("reason", "is required (max 300 characters)");
        }
        if (entry.externalRef() != null && entry.externalRef().startsWith("work:")) {
            var field = entry.externalRef().split(":", 3)[1];
            records.findForUpdate(ctx.businessId(), entry.recordId()).ifPresent(row -> changePaid(ctx, row, field, entry.amount().negate()));
        }
        markVoided(ctx.businessId(), id, ctx.userId(), reason.strip());
        audit.record(ctx.businessId(), ctx.userId(), "MONEY_VOIDED", "money", id.toString(), Map.of("reason", reason.strip()));
        return get(ctx.businessId(), id);
    }

    public void markVoided(UUID businessId, UUID id, UUID actor, String reason) {
        jdbc.sql("update money_entries set voided = true, voided_by = ?, voided_at = ?, void_reason = ? where business_id = ? and id = ?")
                .params(actor, Db.ts(clock.instant()), reason, businessId, id).update();
    }

    public List<Entry> list(AccessContext ctx, LocalDate from, LocalDate to, String kind, String partyKey, UUID recordId,
                            UUID invoiceId) {
        ctx.requireMoney("read");
        StringBuilder sql = new StringBuilder("select * from money_entries where business_id = :b");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("b", ctx.businessId());
        if (from != null) {
            sql.append(" and entry_date >= :from");
            params.put("from", from);
        }
        if (to != null) {
            sql.append(" and entry_date <= :to");
            params.put("to", to);
        }
        if (kind != null && !kind.isBlank()) {
            sql.append(" and kind = :kind");
            params.put("kind", kind.trim().toUpperCase(Locale.ROOT));
        }
        if (partyKey != null && !partyKey.isBlank()) {
            sql.append(" and party_key = :party");
            params.put("party", partyKey);
        }
        if (recordId != null) {
            sql.append(" and (record_id = :rec or party_record_id = :rec)");
            params.put("rec", recordId);
        }
        if (invoiceId != null) {
            sql.append(" and invoice_id = :inv");
            params.put("inv", invoiceId);
        }
        sql.append(" order by entry_date desc, created_at desc limit 500");
        var spec = jdbc.sql(sql.toString());
        for (var e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        List<Entry> entries = new ArrayList<>(spec.query(MAPPER).list());
        if (invoiceId == null && (partyKey == null || partyKey.isBlank())) {
            for (var entry : recordPayments(ctx, from, to, recordId)) {
                if (kind == null || kind.isBlank() || entry.kind().equalsIgnoreCase(kind.trim())) entries.add(entry);
            }
        }
        return entries.stream().sorted(java.util.Comparator.comparing(Entry::date).thenComparing(Entry::createdAt).reversed())
                .limit(500).toList();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<PartyBalance> balances(AccessContext ctx) {
        ctx.requireMoney("read");
        var balances = new LinkedHashMap<String, PartyTotals>();
        var work = WorkDues.load(ctx, records, derived);
        jdbc.sql("""
                        select case when invoice_id is null or kind = 'INVOICE' then record_id end as work_id,
                               kind, party_key, party_record_id, max(party_name) as party_name, sum(amount) as amount
                        from money_entries where business_id = ? and voided = false and party_key is not null
                        group by case when invoice_id is null or kind = 'INVOICE' then record_id end,
                                 kind, party_key, party_record_id""")
                .param(ctx.businessId()).query(rs -> {
                    var party = new WorkDues.Account(Db.uuid(rs, "party_record_id"), rs.getString("party_key"), rs.getString("party_name"));
                    var kind = rs.getString("kind");
                    var amount = rs.getBigDecimal("amount");
                    balances.computeIfAbsent(party.key(), k -> new PartyTotals(party)).posted.merge(kind, amount, BigDecimal::add);
                    work.applyPosting(Db.uuid(rs, "work_id"), kind, amount, party);
                });
        for (var extra : work.remaining()) {
            var p = extra.account();
            var totals = balances.computeIfAbsent(p.key(), k -> new PartyTotals(p));
            if (extra.outgoing()) totals.workPayable = totals.workPayable.add(extra.value());
            else totals.workReceivable = totals.workReceivable.add(extra.value());
        }
        return balances.values().stream().map(PartyTotals::balance)
                .sorted((a, b) -> b.receivable().add(b.payable()).compareTo(a.receivable().add(a.payable()))).toList();
    }

    private static final class PartyTotals {
        final WorkDues.Account party;
        final Map<String, BigDecimal> posted = new LinkedHashMap<>();
        BigDecimal workReceivable = BigDecimal.ZERO;
        BigDecimal workPayable = BigDecimal.ZERO;

        PartyTotals(WorkDues.Account party) { this.party = party; }

        PartyBalance balance() {
            var invoiced = money(posted.get("INVOICE"));
            var received = money(posted.get("PAYMENT_IN"));
            var billed = money(posted.get("BILL"));
            var paid = money(posted.get("PAYMENT_OUT"));
            return new PartyBalance(party.key(), party.id(), party.name(), invoiced, received, billed, paid,
                    money(invoiced.subtract(received).add(workReceivable)), money(billed.subtract(paid).add(workPayable)));
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Summary summary(AccessContext ctx, LocalDate from, LocalDate to) {
        ctx.requireMoney("read");
        UUID businessId = ctx.businessId();
        LocalDate start = from == null ? today().withDayOfMonth(1) : from;
        LocalDate end = to == null ? today() : to;
        Map<String, BigDecimal> byKind = new LinkedHashMap<>();
        Map<String, BigDecimal> expensesByCategory = new LinkedHashMap<>();
        Map<String, BigDecimal> incomeByCategory = new LinkedHashMap<>();
        jdbc.sql("""
                        select kind, category, sum(amount) as total from money_entries
                        where business_id = ? and voided = false and entry_date between ? and ?
                        group by kind, category""")
                .params(businessId, start, end)
                .query(rs -> {
                    String kind = rs.getString("kind");
                    BigDecimal total = rs.getBigDecimal("total");
                    byKind.merge(kind, total, BigDecimal::add);
                    String cat = rs.getString("category") == null ? "uncategorized" : rs.getString("category");
                    if ("EXPENSE".equals(kind)) {
                        expensesByCategory.merge(cat, money(total), BigDecimal::add);
                    } else if ("INCOME".equals(kind)) {
                        incomeByCategory.merge(cat, money(total), BigDecimal::add);
                    }
                });
        BigDecimal income = byKind.getOrDefault("INCOME", BigDecimal.ZERO);
        BigDecimal expenses = byKind.getOrDefault("EXPENSE", BigDecimal.ZERO);
        var payments = recordPayments(ctx, start, end, null);
        BigDecimal jobPaymentsIn = payments.stream().filter(e -> "PAYMENT_IN".equals(e.kind()))
                .map(Entry::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal recordPaymentsOut = payments.stream().filter(e -> "PAYMENT_OUT".equals(e.kind()))
                .map(Entry::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal cashIn = income.add(byKind.getOrDefault("PAYMENT_IN", BigDecimal.ZERO)).add(jobPaymentsIn);
        BigDecimal cashOut = expenses.add(byKind.getOrDefault("PAYMENT_OUT", BigDecimal.ZERO)).add(recordPaymentsOut);
        List<PartyBalance> balances = balances(ctx);
        BigDecimal receivable = balances.stream().map(PartyBalance::receivable).filter(v -> v.signum() > 0)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal payable = balances.stream().map(PartyBalance::payable).filter(v -> v.signum() > 0)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Summary(start, end, money(cashIn), money(cashOut), money(cashIn.subtract(cashOut)), money(income),
                money(expenses), money(byKind.getOrDefault("INVOICE", BigDecimal.ZERO)),
                money(byKind.getOrDefault("BILL", BigDecimal.ZERO)), expensesByCategory, incomeByCategory,
                money(receivable), money(payable), money(jobPaymentsIn));
    }

    /** Dated child receipts can be shared by several rollups (e.g. project and milestone). Count each receipt once. */
    private List<Entry> recordPayments(AccessContext ctx, LocalDate start, LocalDate end, UUID recordFilter) {
        Map<UUID, Entry> result = new LinkedHashMap<>();
        if (!ctx.config().moduleEnabled("records")) return List.of();
        for (var parent : ctx.config().entities()) {
            var mapping = WorkflowRules.payment(parent);
            if (mapping == null) continue;
            var rollup = parent.field(mapping.received()).map(f -> f.rollup()).orElse(null);
            if (rollup == null || !ctx.permissions().can(rollup.entity(), "read")) continue;
            var child = ctx.config().entity(rollup.entity()).orElseThrow();
            if (child.field(rollup.field()).filter(ctx::canSee).isEmpty()) continue;
            var dateField = child.fields().stream().filter(f -> "date".equals(f.type()) && ctx.canSee(f)).findFirst();
            if (dateField.isEmpty()) continue;
            for (var row : records.receiptsWithoutLedgerEntry(ctx.businessId(), child.key(), mapping.outgoing())) {
                if (result.containsKey(row.id())) continue;
                var data = row.data();
                if (FieldValues.isEmpty(data.get(rollup.via()))) continue;
                if (recordFilter != null && !recordFilter.equals(row.id())
                        && !(parent.field(mapping.received()).filter(ctx::canSee).isPresent()
                            && child.field(rollup.via()).filter(ctx::canSee).isPresent()
                            && recordFilter.toString().equals(data.path(rollup.via()).asText()))) continue;
                var amount = FieldValues.decimal(data.get(rollup.field()));
                var iso = data.path(dateField.get().key()).asText("");
                if (amount == null || iso.isBlank()) continue;
                var date = LocalDate.parse(iso);
                if ((start != null && date.isBefore(start)) || (end != null && date.isAfter(end))) continue;
                result.put(row.id(), new Entry(row.id(), mapping.outgoing() ? "PAYMENT_OUT" : "PAYMENT_IN", date,
                        amount, null, null, null, row.id(), null, null, null, null,
                        RecordService.title(ctx.config(), child, data), null, "record:" + child.key(), false, null,
                        row.createdBy(), row.createdAt()));
            }
        }
        return List.copyOf(result.values());
    }

    public BigDecimal paidAgainstInvoice(UUID businessId, UUID invoiceId) {
        return money(jdbc.sql("""
                        select coalesce(sum(amount), 0) from money_entries
                        where business_id = ? and invoice_id = ? and kind = 'PAYMENT_IN' and voided = false""")
                .params(businessId, invoiceId).query(BigDecimal.class).single());
    }

    /**
     * A party is either a record of one of the configured party entities (preferred) or a free-text name.
     * The key groups entries so balances add up per party.
     */
    public Party resolveParty(AccessContext ctx, UUID partyRecordId, String partyName) {
        if (partyRecordId != null) {
            RecordRow row = records.find(ctx.businessId(), partyRecordId)
                    .orElseThrow(() -> ApiException.validation("partyRecordId", "record was not found"));
            List<String> allowed = ctx.config().money().partyEntities();
            if (!allowed.isEmpty() && !allowed.contains(row.entityKey())) {
                throw ApiException.validation("partyRecordId", "must be one of: " + String.join(", ", allowed));
            }
            EntityDef entity = ctx.config().entity(row.entityKey()).orElseThrow(() -> ApiException.notFound("Entity"));
            String name = RecordService.title(ctx.config(), entity, row.data());
            return new Party(row.id(), truncate(name == null || name.isBlank() ? entity.label() : name, 160),
                    "r:" + row.id());
        }
        if (partyName == null || partyName.isBlank()) {
            return null;
        }
        String name = partyName.strip();
        if (name.length() > 160) {
            throw ApiException.validation("partyName", "must be at most 160 characters");
        }
        return nameParty(name);
    }

    public static Party nameParty(String name) {
        String normalized = name.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        return new Party(null, truncate(name.strip(), 160), "n:" + truncate(normalized, 190));
    }

    public Entry get(UUID businessId, UUID id) {
        return jdbc.sql("select * from money_entries where business_id = ? and id = ?").params(businessId, id)
                .query(MAPPER).optional().orElseThrow(() -> ApiException.notFound("Entry"));
    }

    public List<Entry> byInvoice(UUID businessId, UUID invoiceId) {
        return jdbc.sql("select * from money_entries where business_id = ? and invoice_id = ? order by created_at")
                .params(businessId, invoiceId).query(MAPPER).list();
    }

    private Optional<Entry> findByKey(UUID businessId, String key) {
        return jdbc.sql("select * from money_entries where business_id = ? and idempotency_key = ?")
                .params(businessId, key).query(MAPPER).optional();
    }

    private static BigDecimal amount(BigDecimal amount, List<FieldIssue> errors) {
        if (amount == null || amount.signum() <= 0) {
            errors.add(new FieldIssue("amount", "must be greater than zero"));
            return BigDecimal.ONE;
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            errors.add(new FieldIssue("amount", "must have at most 2 decimal places"));
        }
        if (amount.compareTo(new BigDecimal("10000000000")) >= 0) {
            errors.add(new FieldIssue("amount", "is too large"));
        }
        return amount.setScale(2, RoundingMode.HALF_UP);
    }

    public static BigDecimal money(BigDecimal value) {
        return value == null ? BigDecimal.ZERO.setScale(2) : value.setScale(2, RoundingMode.HALF_UP);
    }

    private static void checkLength(String path, String value, int max, List<FieldIssue> errors) {
        if (value != null && value.length() > max) {
            errors.add(new FieldIssue(path, "must be at most " + max + " characters"));
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String truncate(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
