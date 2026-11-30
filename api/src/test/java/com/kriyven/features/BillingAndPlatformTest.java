package com.kriyven.features;

import static org.assertj.core.api.Assertions.assertThat;

import com.kriyven.shared.Secrets;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

/** SaaS plans and subscription billing, plan limits, platform webhooks and operator retention analytics. */
class BillingAndPlatformTest extends FeatureTestSupport {

    private static final String PLATFORM_SECRET = "test-platform-webhook-secret";

    @Test
    void plansArePublicAndCheckoutActivatesOnlyAfterConfirmation() throws Exception {
        Response plans = get("/api/public/plans", null);
        assertThat(plans.status()).isEqualTo(200);
        assertThat(plans.body().findValuesAsText("key")).containsExactly("free", "growth", "pro");
        assertThat(plans.at("/1/priceInr").decimalValue()).isEqualByComparingTo("499");
        assertThat(plans.at("/1/razorpayPlanId").isNull()).isTrue();

        Session owner = register("other");
        Response billing = get(base(owner) + "/billing", owner);
        assertThat(billing.at("/planKey").asText()).isEqualTo("free");
        assertThat(billing.at("/usage/members").asInt()).isEqualTo(1);

        Response checkout = post(base(owner) + "/billing/checkout", owner, Map.of("planKey", "growth"));
        assertThat(checkout.status()).isEqualTo(200);
        assertThat(checkout.at("/checkoutUrl").asText()).startsWith("https://app.example.test/billing/mock-checkout/");
        assertThat(get(base(owner) + "/billing", owner).at("/planKey").asText()).as("not paid yet").isEqualTo("free");

        Response done = post(base(owner) + "/billing/mock-complete", owner,
                Map.of("subscriptionId", checkout.at("/subscriptionId").asText()));
        assertThat(done.at("/planKey").asText()).isEqualTo("growth");
        assertThat(done.at("/limits/maxUsers").asInt()).isEqualTo(100);

        Response cancelled = post(base(owner) + "/billing/cancel", owner, null);
        assertThat(cancelled.at("/status").asText()).isEqualTo("CANCELLED");
        assertThat(cancelled.at("/planKey").asText()).as("paid period continues").isEqualTo("growth");

        Session staff = addMember(owner, "staff");
        assertThat(post(base(staff) + "/billing/checkout", staff, Map.of("planKey", "pro")).status()).isEqualTo(403);
    }

    @Test
    void platformWebhooksMustBeSignedAndAreProcessedOnce() throws Exception {
        Session owner = register("other");
        String subId = post(base(owner) + "/billing/checkout", owner, Map.of("planKey", "pro")).at("/subscriptionId").asText();
        String body = "{\"event\":\"subscription.activated\",\"payload\":{\"subscription\":{\"entity\":{\"id\":\"" + subId
                + "\",\"current_end\":4102444800,\"notes\":{\"plan_key\":\"pro\"}}}}}";

        Response unsigned = webhook(body, "deadbeef", "evt_1");
        assertThat(unsigned.status()).isEqualTo(401);
        assertThat(get(base(owner) + "/billing", owner).at("/planKey").asText()).isEqualTo("free");

        String signature = HexFormat.of().formatHex(Secrets.hmac(PLATFORM_SECRET.getBytes(StandardCharsets.UTF_8), body));
        assertThat(webhook(body, signature, "evt_1").status()).isEqualTo(200);
        assertThat(get(base(owner) + "/billing", owner).at("/planKey").asText()).isEqualTo("pro");

        String halted = "{\"event\":\"subscription.halted\",\"payload\":{\"subscription\":{\"entity\":{\"id\":\"" + subId + "\"}}}}";
        String haltedSig = HexFormat.of().formatHex(Secrets.hmac(PLATFORM_SECRET.getBytes(StandardCharsets.UTF_8), halted));
        assertThat(webhook(halted, haltedSig, "evt_2").status()).isEqualTo(200);
        assertThat(get(base(owner) + "/billing", owner).at("/planKey").asText()).isEqualTo("free");
        // A redelivered (already processed) activation must not re-upgrade.
        assertThat(webhook(body, signature, "evt_1").status()).isEqualTo(200);
        assertThat(get(base(owner) + "/billing", owner).at("/planKey").asText()).isEqualTo("free");
    }

    @Test
    void freePlanLimitsTeamSize() throws Exception {
        Session owner = register("other");
        for (int i = 0; i < 9; i++) {
            addMember(owner, "staff");
        }
        Response eleventh = post(base(owner) + "/members", owner, Map.of("email", unique("extra"),
                "displayName", "Extra", "password", "member-pass-123", "role", "staff"));
        assertThat(eleventh.status()).isEqualTo(402);
        assertThat(eleventh.at("/code").asText()).isEqualTo("PLAN_LIMIT_REACHED");
    }

    @Test
    void retentionAnalyticsAreForVerifiedPlatformAdminsOnly() throws Exception {
        Session customer = register("other");
        createId(customer, "customer", Map.of("name", "First customer"));
        assertThat(get("/api/platform/analytics", customer).status()).isEqualTo(403);

        Session admin = register(Map.of("templateKey", "other", "email", "platform-admin@example.test"));
        assertThat(get("/api/platform/analytics", admin).status()).as("email not verified yet").isEqualTo(403);
        String token = tokenFrom(messagesTo("platform-admin@example.test").get(0).body(), "token");
        post("/api/auth/verify-email/confirm", null, Map.of("token", token));
        assertThat(get("/api/auth/me", admin).at("/user/platformAdmin").asBoolean()).isTrue();

        Response analytics = get("/api/platform/analytics", admin);
        assertThat(analytics.status()).isEqualTo(200);
        assertThat(analytics.at("/businesses").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(analytics.at("/dailyActiveUsers").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(analytics.at("/signupsByWeek")).hasSize(12);
        assertThat(analytics.at("/cohorts")).hasSize(8);
        assertThat(analytics.at("/cohorts/7/size").asInt()).as("this week's cohort").isGreaterThanOrEqualTo(2);
        assertThat(analytics.at("/cohorts/7/retainedPercent/0").asInt()).isEqualTo(100);
        assertThat(analytics.at("/plans/free").asInt()).isGreaterThanOrEqualTo(2);
    }

    private Response webhook(String body, String signature, String eventId) throws Exception {
        var req = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .request(HttpMethod.POST, "/api/webhooks/razorpay/platform")
                .contentType("application/json").content(body)
                .header("X-Razorpay-Signature", signature).header("X-Razorpay-Event-Id", eventId);
        var result = mvc.perform(req).andReturn();
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return new Response(result.getResponse().getStatus(),
                content.isBlank() ? mapper.createObjectNode() : mapper.readTree(content));
    }
}
