package com.kriyven.payments;

import com.kriyven.billing.PlanService;
import com.kriyven.billing.SubscriptionService;
import com.kriyven.billing.SubscriptionService.BillingView;
import com.kriyven.billing.SubscriptionService.Checkout;
import com.kriyven.business.BusinessRepository;
import com.kriyven.business.TenantAccess;
import com.kriyven.invoicing.InvoiceService;
import com.kriyven.invoicing.InvoiceService.InvoiceView;
import com.kriyven.money.MoneyService;
import com.kriyven.payments.PaymentService.LinkView;
import com.kriyven.payments.PaymentService.Status;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.KriyvenProperties;
import com.kriyven.shared.KriyvenProperties.Billing.Plan;
import com.kriyven.shared.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Payment connection, payment links, SaaS billing, provider webhooks and the public invoice/checkout pages. */
@RestController
public class PaymentController {

    public record ConnectRequest(@NotBlank @Size(max = 100) String keyId, @NotBlank @Size(max = 200) String keySecret,
                                 @NotBlank @Size(max = 200) String webhookSecret) {
    }

    public record CheckoutRequest(@NotBlank @Size(max = 24) String planKey) {
    }

    public record MockCompleteRequest(@NotBlank @Size(max = 60) String subscriptionId) {
    }

    public record MockLinkView(String invoiceNumber, String businessName, BigDecimal amountDue, String status) {
    }

    private final TenantAccess access;
    private final PaymentService payments;
    private final SubscriptionService subscriptions;
    private final PlanService plans;
    private final InvoiceService invoices;
    private final MoneyService money;
    private final BusinessRepository businesses;
    private final RateLimiter rateLimiter;
    private final KriyvenProperties properties;

    public PaymentController(TenantAccess access, PaymentService payments, SubscriptionService subscriptions,
                             PlanService plans, InvoiceService invoices, MoneyService money,
                             BusinessRepository businesses, RateLimiter rateLimiter, KriyvenProperties properties) {
        this.access = access;
        this.payments = payments;
        this.subscriptions = subscriptions;
        this.plans = plans;
        this.invoices = invoices;
        this.money = money;
        this.businesses = businesses;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
    }

    // ---- business payment settings and links

    @GetMapping("/api/businesses/{businessId}/payments/status")
    public Status status(@PathVariable UUID businessId) {
        return payments.status(access.require(businessId));
    }

    @PutMapping("/api/businesses/{businessId}/payments/razorpay")
    public Status connect(@PathVariable UUID businessId, @Valid @RequestBody ConnectRequest r) {
        return payments.connect(access.require(businessId), r.keyId(), r.keySecret(), r.webhookSecret());
    }

    @DeleteMapping("/api/businesses/{businessId}/payments/razorpay")
    public Status disconnect(@PathVariable UUID businessId) {
        return payments.disconnect(access.require(businessId));
    }

    @PostMapping("/api/businesses/{businessId}/invoices/{invoiceId}/payment-link")
    @ResponseStatus(HttpStatus.CREATED)
    public LinkView paymentLink(@PathVariable UUID businessId, @PathVariable UUID invoiceId) {
        return payments.createLink(access.require(businessId), invoiceId);
    }

    // ---- SaaS billing

    @GetMapping("/api/public/plans")
    public List<Plan> publicPlans() {
        return plans.plans().stream()
                .map(p -> new Plan(p.key(), p.name(), p.priceInr(), p.maxUsers(), p.maxRecordsPerMonth(), null))
                .toList();
    }

    @GetMapping("/api/businesses/{businessId}/billing")
    public BillingView billing(@PathVariable UUID businessId) {
        return subscriptions.view(access.require(businessId));
    }

    @PostMapping("/api/businesses/{businessId}/billing/checkout")
    public Checkout checkout(@PathVariable UUID businessId, @Valid @RequestBody CheckoutRequest r) {
        return subscriptions.checkout(access.require(businessId), r.planKey());
    }

    @PostMapping("/api/businesses/{businessId}/billing/mock-complete")
    public BillingView mockComplete(@PathVariable UUID businessId, @Valid @RequestBody MockCompleteRequest r) {
        return subscriptions.mockComplete(access.require(businessId), r.subscriptionId());
    }

    @PostMapping("/api/businesses/{businessId}/billing/cancel")
    public BillingView cancel(@PathVariable UUID businessId) {
        return subscriptions.cancel(access.require(businessId));
    }

    // ---- webhooks (signature verified; raw body is required for the HMAC)

    @PostMapping("/api/webhooks/razorpay/business/{businessId}")
    public Map<String, String> businessWebhook(@PathVariable UUID businessId, @RequestBody String body,
                                               @RequestHeader(name = "X-Razorpay-Signature", required = false) String signature,
                                               @RequestHeader(name = "X-Razorpay-Event-Id", required = false) String eventId) {
        payments.handleWebhook(businessId, body, signature, eventId);
        return Map.of("status", "ok");
    }

    @PostMapping("/api/webhooks/razorpay/platform")
    public Map<String, String> platformWebhook(@RequestBody String body,
                                               @RequestHeader(name = "X-Razorpay-Signature", required = false) String signature,
                                               @RequestHeader(name = "X-Razorpay-Event-Id", required = false) String eventId) {
        subscriptions.handleWebhook(body, signature, eventId);
        return Map.of("status", "ok");
    }

    // ---- public pages

    @GetMapping("/api/public/invoices/{token}")
    public InvoiceView publicInvoice(@PathVariable String token, HttpServletRequest http) {
        rateLimiter.check("public-invoice:" + http.getRemoteAddr(), properties.rateLimit().publicPerMinute());
        return invoices.publicView(token);
    }

    @GetMapping("/api/public/mock-payments/{linkId}")
    public MockLinkView mockLink(@PathVariable String linkId) {
        var inv = payments.mockLink(linkId).orElseThrow(() -> ApiException.notFound("Payment link"));
        BigDecimal due = MoneyService.money(inv.grandTotal().subtract(money.paidAgainstInvoice(inv.businessId(), inv.id())));
        String name = businesses.findById(inv.businessId()).map(b -> b.name()).orElse("");
        return new MockLinkView(inv.number(), name, due.max(BigDecimal.ZERO), inv.status());
    }

    @PostMapping("/api/public/mock-payments/{linkId}/pay")
    public Map<String, Object> mockPay(@PathVariable String linkId, HttpServletRequest http) {
        rateLimiter.check("mock-pay:" + http.getRemoteAddr(), properties.rateLimit().publicPerMinute());
        BigDecimal paid = payments.mockPay(linkId);
        return Map.of("status", "paid", "amount", paid);
    }
}
