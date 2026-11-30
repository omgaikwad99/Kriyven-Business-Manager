package com.kriyven.invoicing;

import com.kriyven.audit.AuditService;
import com.kriyven.business.AccessContext;
import com.kriyven.business.BusinessRepository;
import com.kriyven.messaging.OutboxService;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.Db;
import com.kriyven.shared.FieldIssue;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Legal and tax details printed on invoices. The state code is taken from the GSTIN when one is given. */
@Service
public class BusinessProfileService {

    public record Profile(String businessName, String legalName, String gstin, String address, String stateCode,
                          String phone, String email, String upiId, String invoicePrefix, String invoiceTerms) {
        public boolean gstRegistered() {
            return gstin != null;
        }

        public String displayName() {
            return legalName != null ? legalName : businessName;
        }
    }

    private static final Pattern PREFIX = Pattern.compile("^[A-Z0-9-]{1,5}$");
    private static final Pattern UPI = Pattern.compile("^[a-zA-Z0-9._-]{2,64}@[a-zA-Z0-9.-]{2,32}$");

    private final JdbcClient jdbc;
    private final BusinessRepository businesses;
    private final AuditService audit;
    private final Clock clock;

    public BusinessProfileService(JdbcClient jdbc, BusinessRepository businesses, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.businesses = businesses;
        this.audit = audit;
        this.clock = clock;
    }

    public Profile get(UUID businessId) {
        String name = businesses.findById(businessId).map(b -> b.name()).orElse("");
        return jdbc.sql("select * from business_profiles where business_id = ?").param(businessId)
                .query((rs, i) -> new Profile(name, rs.getString("legal_name"), rs.getString("gstin"),
                        rs.getString("address"), rs.getString("state_code"), rs.getString("phone"), rs.getString("email"),
                        rs.getString("upi_id"), rs.getString("invoice_prefix"), rs.getString("invoice_terms")))
                .optional()
                .orElse(new Profile(name, null, null, null, null, null, null, null, "INV", null));
    }

    @Transactional
    public Profile update(AccessContext ctx, Profile in) {
        ctx.requireOwner();
        List<FieldIssue> errors = new ArrayList<>();
        String gstin = clean(in.gstin()) == null ? null : in.gstin().trim().toUpperCase(Locale.ROOT);
        if (gstin != null && !Gst.validGstin(gstin)) {
            errors.add(new FieldIssue("gstin", "is not a valid GSTIN (check the 15 characters)"));
        }
        String stateCode = gstin != null ? gstin.substring(0, 2) : clean(in.stateCode());
        if (stateCode != null && !Gst.validStateCode(stateCode)) {
            errors.add(new FieldIssue("stateCode", "must be a 2-digit GST state code, e.g. 27 for Maharashtra"));
        }
        String phone = clean(in.phone());
        if (phone != null && OutboxService.normalizePhone(phone) == null) {
            errors.add(new FieldIssue("phone", "is not a valid phone number"));
        }
        String email = clean(in.email());
        if (email != null && OutboxService.normalizeEmail(email) == null) {
            errors.add(new FieldIssue("email", "is not a valid email address"));
        }
        String upi = clean(in.upiId());
        if (upi != null && !UPI.matcher(upi).matches()) {
            errors.add(new FieldIssue("upiId", "must look like name@bank"));
        }
        String prefix = clean(in.invoicePrefix()) == null ? "INV" : in.invoicePrefix().trim().toUpperCase(Locale.ROOT);
        if (!PREFIX.matcher(prefix).matches()) {
            errors.add(new FieldIssue("invoicePrefix", "must be 1-5 letters, digits or '-'"));
        }
        length("legalName", in.legalName(), 160, errors);
        length("address", in.address(), 500, errors);
        length("invoiceTerms", in.invoiceTerms(), 500, errors);
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        int updated = jdbc.sql("""
                        update business_profiles set legal_name = ?, gstin = ?, address = ?, state_code = ?, phone = ?,
                            email = ?, upi_id = ?, invoice_prefix = ?, invoice_terms = ?, updated_at = ?
                        where business_id = ?""")
                .params(clean(in.legalName()), gstin, clean(in.address()), stateCode, phone, email, upi, prefix,
                        clean(in.invoiceTerms()), Db.ts(clock.instant()), ctx.businessId())
                .update();
        if (updated == 0) {
            jdbc.sql("""
                            insert into business_profiles (business_id, legal_name, gstin, address, state_code, phone, email,
                                upi_id, invoice_prefix, invoice_terms, updated_at)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(ctx.businessId(), clean(in.legalName()), gstin, clean(in.address()), stateCode, phone, email,
                            upi, prefix, clean(in.invoiceTerms()), Db.ts(clock.instant()))
                    .update();
        }
        audit.record(ctx.businessId(), ctx.userId(), "PROFILE_UPDATED", "business", ctx.businessId().toString(), Map.of());
        return get(ctx.businessId());
    }

    private static String clean(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static void length(String path, String value, int max, List<FieldIssue> errors) {
        if (value != null && value.length() > max) {
            errors.add(new FieldIssue(path, "must be at most " + max + " characters"));
        }
    }
}
