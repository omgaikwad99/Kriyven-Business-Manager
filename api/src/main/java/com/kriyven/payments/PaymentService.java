package com.kriyven.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kriyven.audit.AuditService;
import com.kriyven.automation.NotificationService;
import com.kriyven.business.AccessContext;
import com.kriyven.config.ConfigValidator;
import com.kriyven.invoicing.InvoiceService;
import com.kriyven.invoicing.InvoiceService.InvoiceRef;
import com.kriyven.money.MoneyService;
import com.kriyven.money.MoneyService.Party;
import com.kriyven.money.MoneyService.Posting;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.Db;
import com.kriyven.shared.KriyvenProperties;
import com.kriyven.shared.Secrets;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

/**
 * Online payments for invoices. Each business connects its own Razorpay account (money goes straight to the
 * business, never through Kriyven); keys are encrypted at rest. Payments are recorded only from signature-verified
 * webhooks, never from browser redirects. With {@code kriyven.payments.provider=mock} a simulated checkout is used.
 */
@Service
public class PaymentService {

    public static final UUID SYSTEM_ACTOR = new UUID(0, 0);
    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    private static final Pattern KEY_ID = Pattern.compile("^rzp_(test|live)_[A-Za-z0-9]{6,40}$");

    public record Status(String provider, boolean connected, String keyId, String webhookUrl) {
    }

    public record LinkView(String url, String provider) {
    }

    private record Account(String keyId, String keySecret, String webhookSecret) {
    }

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final InvoiceService invoices;
    private final MoneyService money;
    private final NotificationService notifications;
    private final AuditService audit;
    private final Secrets secrets;
    private final KriyvenProperties properties;
    private final RestClient.Builder http;
    private final Clock clock;

    public PaymentService(JdbcClient jdbc, ObjectMapper mapper, InvoiceService invoices, MoneyService money,
                          NotificationService notifications, AuditService audit, Secrets secrets,
                          KriyvenProperties properties, RestClient.Builder http, Clock clock) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.invoices = invoices;
        this.money = money;
        this.notifications = notifications;
        this.audit = audit;
        this.secrets = secrets;
        this.properties = properties;
        this.http = http;
        this.clock = clock;
    }

    public boolean mockMode() {
        return "mock".equals(properties.payments().provider());
    }

    public Status status(AccessContext ctx) {
        ctx.requireMoney("read");
        if (mockMode()) {
            return new Status("mock", true, null, null);
        }
        Optional<String> keyId = jdbc.sql("select key_id from payment_accounts where business_id = ?")
                .param(ctx.businessId()).query(String.class).optional();
        return new Status("razorpay", keyId.isPresent(), keyId.map(PaymentService::mask).orElse(null),
                webhookUrl(ctx.businessId()));
    }

    @Transactional
    public Status connect(AccessContext ctx, String keyId, String keySecret, String webhookSecret) {
        ctx.requireOwner();
        if (mockMode()) {
            throw ApiException.unprocessable("PAYMENTS_MOCK", "Payments run in demo mode on this server; no keys are needed");
        }
        if (keyId == null || !KEY_ID.matcher(keyId.trim()).matches()) {
            throw ApiException.validation("keyId", "must be a Razorpay key id like rzp_live_XXXXXXXX");
        }
        if (keySecret == null || keySecret.isBlank() || webhookSecret == null || webhookSecret.isBlank()) {
            throw ApiException.validation("keySecret", "key secret and webhook secret are required");
        }
        jdbc.sql("delete from payment_accounts where business_id = ?").param(ctx.businessId()).update();
        jdbc.sql("""
                        insert into payment_accounts (business_id, provider, key_id, key_secret_enc, webhook_secret_enc,
                                                      updated_by, updated_at)
                        values (?, 'razorpay', ?, ?, ?, ?, ?)""")
                .params(ctx.businessId(), keyId.trim(), secrets.encrypt(keySecret.trim()), secrets.encrypt(webhookSecret.trim()),
                        ctx.userId(), Db.ts(clock.instant()))
                .update();
        audit.record(ctx.businessId(), ctx.userId(), "PAYMENTS_CONNECTED", "business", ctx.businessId().toString(),
                Map.of("keyId", mask(keyId.trim())));
        return status(ctx);
    }

    @Transactional
    public Status disconnect(AccessContext ctx) {
        ctx.requireOwner();
        jdbc.sql("delete from payment_accounts where business_id = ?").param(ctx.businessId()).update();
        audit.record(ctx.businessId(), ctx.userId(), "PAYMENTS_DISCONNECTED", "business", ctx.businessId().toString(), Map.of());
        return status(ctx);
    }

    /** Creates (or returns the existing) payment link for the invoice's outstanding balance. */
    @Transactional
    public LinkView createLink(AccessContext ctx, UUID invoiceId) {
        ctx.requireMoney("invoice");
        InvoiceRef inv = invoices.ref(ctx.businessId(), invoiceId).orElseThrow(() -> ApiException.notFound("Invoice"));
        if (!"ISSUED".equals(inv.status())) {
            throw ApiException.unprocessable("INVOICE_CANCELLED", "A cancelled invoice cannot be paid");
        }
        if (inv.paymentLinkUrl() != null) {
            return new LinkView(inv.paymentLinkUrl(), mockMode() ? "mock" : "razorpay");
        }
        BigDecimal due = inv.grandTotal().subtract(money.paidAgainstInvoice(ctx.businessId(), invoiceId));
        if (due.compareTo(BigDecimal.ONE) < 0) {
            throw ApiException.unprocessable("NOTHING_DUE", "This invoice is already paid");
        }
        String linkId;
        String url;
        if (mockMode()) {
            linkId = "plink_mock_" + Secrets.randomToken().substring(0, 14);
            url = properties.app().baseUrl() + "/pay/mock/" + linkId;
        } else {
            Account account = account(ctx.businessId())
                    .orElseThrow(() -> ApiException.unprocessable("PAYMENTS_NOT_CONNECTED",
                            "Connect your Razorpay account in Settings → Payments first"));
            RazorpayClient.Link link = client(account).createPaymentLink(invoiceId.toString(), due,
                    "Invoice " + inv.number(), inv.buyerName(), inv.buyerPhone(), inv.buyerEmail(),
                    invoices.publicUrl(invoiceId), Map.of("invoice_id", invoiceId.toString(), "invoice_number", inv.number()));
            linkId = link.id();
            url = link.url();
        }
        invoices.attachPaymentLink(ctx.businessId(), invoiceId, linkId, url);
        audit.record(ctx.businessId(), ctx.userId(), "PAYMENT_LINK_CREATED", "invoice", invoiceId.toString(),
                Map.of("amount", due.toPlainString()));
        return new LinkView(url, mockMode() ? "mock" : "razorpay");
    }

    /** Razorpay webhook for one business: verify HMAC signature, de-duplicate, then record the payment. */
    @Transactional
    public void handleWebhook(UUID businessId, String body, String signature, String eventId) {
        Account account = account(businessId).orElseThrow(() -> ApiException.notFound("Payment account"));
        if (!Secrets.validHexSignature(account.webhookSecret(), body, signature)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE", "Webhook signature is invalid");
        }
        if (!firstDelivery("razorpay", eventId, body)) {
            return;
        }
        JsonNode event = parse(body);
        if (!"payment_link.paid".equals(event.path("event").asText())) {
            return;
        }
        JsonNode link = event.path("payload").path("payment_link").path("entity");
        JsonNode payment = event.path("payload").path("payment").path("entity");
        Optional<InvoiceRef> inv = invoices.refByPaymentLink(link.path("id").asText(""), true)
                .filter(i -> i.businessId().equals(businessId));
        if (inv.isEmpty()) {
            log.warn("Razorpay webhook for unknown payment link in business {}", businessId);
            return;
        }
        BigDecimal amount = BigDecimal.valueOf(payment.path("amount").asLong(link.path("amount_paid").asLong(0))).movePointLeft(2);
        String paymentId = payment.path("id").asText(null);
        recordPayment(inv.get(), amount, paymentId == null ? "rzp_link_" + link.path("id").asText() : paymentId);
    }

    /** Demo checkout: simulates the customer paying the outstanding balance. Disabled unless provider=mock. */
    @Transactional
    public BigDecimal mockPay(String linkId) {
        if (!mockMode()) {
            throw ApiException.notFound("Payment link");
        }
        InvoiceRef inv = invoices.refByPaymentLink(linkId, true).orElseThrow(() -> ApiException.notFound("Payment link"));
        if (!"ISSUED".equals(inv.status())) {
            throw ApiException.unprocessable("INVOICE_CANCELLED", "This invoice was cancelled");
        }
        BigDecimal due = inv.grandTotal().subtract(money.paidAgainstInvoice(inv.businessId(), inv.id()));
        if (due.signum() <= 0) {
            throw ApiException.unprocessable("NOTHING_DUE", "This invoice is already paid");
        }
        recordPayment(inv, due, "mockpay_" + Secrets.randomToken().substring(0, 16));
        return due;
    }

    public Optional<InvoiceRef> mockLink(String linkId) {
        return mockMode() ? invoices.refByPaymentLink(linkId, false) : Optional.empty();
    }

    private void recordPayment(InvoiceRef inv, BigDecimal amount, String externalRef) {
        if (amount.signum() <= 0) {
            return;
        }
        Party party = new Party(inv.partyRecordId(), inv.buyerName(), inv.partyKey());
        money.post(inv.businessId(), SYSTEM_ACTOR, new Posting("PAYMENT_IN", money.today(), MoneyService.money(amount),
                party, null, inv.id(), null, null, "online", inv.number(), "Paid online", externalRef, null));
        audit.record(inv.businessId(), null, "PAYMENT_RECEIVED", "invoice", inv.id().toString(),
                Map.of("amount", amount.toPlainString(), "reference", externalRef));
        notifications.notifyRoles(inv.businessId(), List.of(ConfigValidator.OWNER),
                "Payment received: Rs " + MoneyService.money(amount).toPlainString() + " for invoice " + inv.number(),
                null, null);
    }

    /** Returns false when this provider event was already processed (providers retry deliveries). */
    public boolean firstDelivery(String provider, String eventId, String body) {
        String id = provider + ":" + (eventId == null || eventId.isBlank() ? Secrets.sha256Hex(body) : eventId.trim());
        String key = id.length() > 120 ? id.substring(0, 120) : id;
        if (jdbc.sql("select count(*) from webhook_events where id = ?").param(key).query(Integer.class).single() > 0) {
            return false;
        }
        try {
            jdbc.sql("insert into webhook_events (id, provider, received_at) values (?, ?, ?)")
                    .params(key, provider, Db.ts(clock.instant())).update();
            return true;
        } catch (DuplicateKeyException duplicate) {
            throw ApiException.conflict("This event is being processed; retry later");
        }
    }

    private JsonNode parse(String body) {
        try {
            return mapper.readTree(body);
        } catch (IOException e) {
            throw ApiException.validation("body", "is not valid JSON");
        }
    }

    private Optional<Account> account(UUID businessId) {
        return jdbc.sql("select * from payment_accounts where business_id = ?").param(businessId)
                .query((rs, i) -> new Account(rs.getString("key_id"), secrets.decrypt(rs.getString("key_secret_enc")),
                        secrets.decrypt(rs.getString("webhook_secret_enc"))))
                .optional();
    }

    private RazorpayClient client(Account account) {
        return new RazorpayClient(http, mapper, properties.payments().razorpay().baseUrl(), account.keyId(), account.keySecret());
    }

    private String webhookUrl(UUID businessId) {
        return properties.app().baseUrl() + "/api/webhooks/razorpay/business/" + businessId;
    }

    private static String mask(String keyId) {
        return keyId.length() <= 12 ? keyId : keyId.substring(0, 12) + "…";
    }
}
