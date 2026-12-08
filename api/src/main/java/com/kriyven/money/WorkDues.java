package com.kriyven.money;

import com.kriyven.business.AccessContext;
import com.kriyven.config.ConfigVisibility;
import com.kriyven.config.FieldValues;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.config.model.BusinessConfig.PaymentDef;
import com.kriyven.config.model.BusinessConfig.RollupDef;
import com.kriyven.records.DerivedValues;
import com.kriyven.records.RecordRepository;
import com.kriyven.records.RecordRow;
import com.kriyven.records.RecordService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Read-time obligations from configured work records, including records created before Money was enabled. */
final class WorkDues {
    record Account(UUID id, String key, String name) {}
    record Amount(Account account, boolean outgoing, BigDecimal value) {}
    private record Work(RecordRow row, EntityDef entity, PaymentDef payment, RollupDef rollup) {
        BigDecimal value(String field) {
            var value = FieldValues.decimal(row.data().get(field));
            return value == null ? BigDecimal.ZERO : value;
        }
    }

    private static final Set<String> CANCELLED = Set.of("cancelled", "canceled", "rejected", "failed", "void", "voided", "lost");
    private static final class Obligation {
        final Account account;
        final boolean outgoing;
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal installments = BigDecimal.ZERO;
        BigDecimal received = BigDecimal.ZERO;
        final Map<Account, BigDecimal> billedTo = new LinkedHashMap<>();
        Obligation(Account account, boolean outgoing) { this.account = account; this.outgoing = outgoing; }
    }

    private final Map<UUID, Obligation> roots = new LinkedHashMap<>();
    private final Map<UUID, Obligation> charges = new HashMap<>();
    private final Map<UUID, Obligation> credits = new HashMap<>();
    private final Map<UUID, BigDecimal> creditLimits = new HashMap<>();
    private final List<Amount> mirroredPayments = new ArrayList<>();

    static WorkDues load(AccessContext ctx, RecordRepository records, DerivedValues derived) {
        WorkDues result = new WorkDues();
        if (!ctx.config().moduleEnabled("records")) return result;
        Map<String, List<RecordRow>> rows = new HashMap<>();
        Map<String, Map<UUID, Account>> parties = new HashMap<>();
        Map<UUID, Work> work = new LinkedHashMap<>();
        for (var entity : ctx.config().entities()) {
            var payment = ConfigVisibility.visiblePayment(entity, ctx.permissions());
            if (payment == null || !ctx.permissions().can(entity.key(), "read")) continue;
            var rollup = entity.field(payment.received()).orElseThrow().rollup();
            var active = records.listByEntity(ctx.businessId(), entity.key()).stream()
                    .filter(r -> r.stage() == null || !CANCELLED.contains(r.stage())).toList();
            if (active.isEmpty()) continue;
            var data = derived.enrich(ctx.businessId(), ctx.config(), entity, active);
            for (var row : active) work.put(row.id(), new Work(row.withData(data.get(row.id())), entity, payment, rollup));
        }
        // A project and its milestones can both sum the very same installment receipts.
        for (var w : work.values()) {
            Work parent = w;
            if (w.rollup != null) for (var field : w.entity.fields()) {
                if (!"reference".equals(field.type()) || !ctx.canSee(field)) continue;
                var related = work.get(reference(w.row, field.key()));
                if (related != null && related.rollup != null && related.payment.outgoing() == w.payment.outgoing()
                        && related.rollup.entity().equals(w.rollup.entity()) && related.rollup.field().equals(w.rollup.field())) {
                    parent = related;
                    break;
                }
            }
            var root = parent;
            var group = result.roots.computeIfAbsent(root.row.id(), unused ->
                    new Obligation(account(ctx, root, parties, records), root.payment.outgoing()));
            var received = w.value(w.payment.received());
            var gross = w.value(w.payment.balance()).add(received);
            if (root == w) group.total = gross;
            else group.installments = group.installments.add(gross);
            result.charges.put(w.row.id(), group);
            if (w.rollup == null) result.addCredit(w.row.id(), group, received);
        }
        var processedRollups = new HashSet<RollupDef>();
        // Each receipt is counted once even when it references both the project and a milestone.
        for (var w : work.values()) {
            if (w.rollup == null) continue;
            if (!processedRollups.add(w.rollup)) continue;
            var children = rows.computeIfAbsent(w.rollup.entity(), key -> records.listByEntity(ctx.businessId(), key));
            for (var child : children) {
                var parentId = reference(child, w.rollup.via());
                var owner = work.get(parentId);
                if (owner == null || !w.rollup.equals(owner.rollup)) continue;
                var amount = FieldValues.decimal(child.data().get(w.rollup.field()));
                if (amount != null) result.addCredit(child.id(), result.charges.get(parentId), amount);
            }
        }
        for (var group : result.roots.values()) if (group.total.signum() == 0) group.total = group.installments;
        return result;
    }

    private void addCredit(UUID id, Obligation group, BigDecimal amount) {
        if (credits.putIfAbsent(id, group) != null) return;
        creditLimits.put(id, amount);
        group.received = group.received.add(amount);
    }

    private static UUID reference(RecordRow row, String field) {
        var node = row.data().get(field);
        if (node == null || !node.isTextual() || node.asText().isBlank()) return null;
        try { return UUID.fromString(node.asText()); } catch (IllegalArgumentException e) { return null; }
    }

    private static Account account(AccessContext ctx, Work w, Map<String, Map<UUID, Account>> cache, RecordRepository records) {
        var parties = ctx.config().money().partyEntities();
        if (!parties.contains(w.entity.key())) for (var field : w.entity.fields()) {
            if (!"reference".equals(field.type()) || !ctx.canSee(field) || !parties.contains(field.target())
                    || !ctx.permissions().can(field.target(), "read")) continue;
            UUID id = reference(w.row, field.key());
            if (id == null) continue;
            var account = cache.computeIfAbsent(field.target(), key -> {
                var target = ctx.config().entity(key).orElseThrow();
                Map<UUID, Account> names = new HashMap<>();
                for (var party : records.listByEntity(ctx.businessId(), key)) {
                    names.put(party.id(), new Account(party.id(), "r:" + party.id(), RecordService.title(ctx.config(), target, party.data())));
                }
                return names;
            }).get(id);
            if (account != null) return account;
        }
        UUID id = w.row.id();
        boolean isParty = parties.contains(w.entity.key());
        return new Account(isParty ? id : null, (isParty ? "r:" : "work:") + id, RecordService.title(ctx.config(), w.entity, w.row.data()));
    }

    /** The posted portion already appears in the ledger. Only the remaining work amount is added to dues. */
    void applyPosting(UUID record, String kind, BigDecimal amount, Account postedParty) {
        var group = charges.get(record);
        if (group != null && kind.equals(group.outgoing ? "BILL" : "INVOICE")) {
            var covered = group.total.max(BigDecimal.ZERO).min(amount);
            group.total = group.total.subtract(covered);
            group.billedTo.merge(postedParty, covered, BigDecimal::add);
        }
        group = credits.get(record);
        if (group != null && kind.equals(group.outgoing ? "PAYMENT_OUT" : "PAYMENT_IN")) {
            var covered = amount.min(creditLimits.get(record)).max(BigDecimal.ZERO);
            if (covered.signum() > 0) mirroredPayments.add(new Amount(postedParty, group.outgoing, covered));
            creditLimits.put(record, creditLimits.get(record).subtract(covered));
        }
    }

    List<Amount> remaining() {
        var amounts = new ArrayList<>(mirroredPayments);
        for (var g : roots.values()) {
            var balance = g.total.subtract(g.received);
            // A job without a customer can later be invoiced to a named buyer. Apply any
            // remaining receipt credit to the billed portion under that buyer's ledger key.
            for (var bill : g.billedTo.entrySet()) {
                if (balance.signum() >= 0) break;
                var credit = balance.negate().min(bill.getValue());
                amounts.add(new Amount(bill.getKey(), g.outgoing, credit.negate()));
                balance = balance.add(credit);
            }
            if (balance.signum() != 0) amounts.add(new Amount(g.account, g.outgoing, balance));
        }
        return amounts;
    }
}
