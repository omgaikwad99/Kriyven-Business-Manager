package com.kriyven;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class SecurityAndTenancyTest extends ApiTestSupport {

    @Test
    void protectedEndpointsRequireAValidToken() throws Exception {
        Session owner = register("other");
        assertThat(get(base(owner) + "/workspace", null).status()).isEqualTo(401);
        assertThat(get("/api/auth/me", null).status()).isEqualTo(401);
        String tampered = owner.token().substring(0, owner.token().length() - 4) + "abcd";
        assertThat(call(HttpMethod.GET, "/api/auth/me", tampered, null, null).status()).isEqualTo(401);
        Response problem = get("/api/businesses", null);
        assertThat(problem.at("/code").asText()).isEqualTo("UNAUTHENTICATED");
        assertThat(get("/api/templates", null).status()).isEqualTo(200);
    }

    @Test
    void loginAndRegistrationValidateInput() throws Exception {
        assertThat(post("/api/auth/register", null, Map.of("email", "not-an-email", "password", "short",
                "displayName", "", "businessName", "x")).status()).isEqualTo(422);
        Session owner = register("other");
        String email = get("/api/auth/me", owner).at("/user/email").asText();
        assertThat(post("/api/auth/login", null, Map.of("email", email, "password", "wrong-password")).status())
                .isEqualTo(401);
        assertThat(post("/api/auth/login", null, Map.of("email", email.toUpperCase(), "password", "correct-horse-battery"))
                .status()).isEqualTo(200);
        Response duplicate = post("/api/auth/register", null, Map.of("email", email, "password", "another-pass-1",
                "displayName", "Dup", "businessName", "Dup"));
        assertThat(duplicate.status()).isEqualTo(409);
        assertThat(post("/api/auth/register", null, Map.of("email", unique("x"), "password", "another-pass-1",
                "displayName", "X", "businessName", "X", "templateKey", "doesNotExist")).status()).isEqualTo(422);
    }

    @Test
    void businessesAreIsolatedFromEachOther() throws Exception {
        Session a = register("other");
        Session b = register("other");
        String recordOfA = createId(a, "workItem", Map.of("title", "Secret work", "amount", 100));
        String itemOfA = post(base(a) + "/items", a, Map.of("sku", "A-1", "name", "A item", "unit", "pcs")).at("/id").asText();

        // Using another business id in the path is not enough: membership is checked server-side.
        for (String path : new String[]{"/workspace", "/config/versions", "/approvals", "/notifications", "/items",
                "/dashboards/main", "/reports/pending", "/entities/workItem/records", "/referrals"}) {
            assertThat(get(base(a) + path, b).status()).as(path).isEqualTo(404);
        }
        assertThat(patch(records(a, "workItem") + "/" + recordOfA, b, Map.of("data", Map.of("title", "x"), "version", 1))
                .status()).isEqualTo(404);
        // Ids from another tenant are invisible even through the caller's own business path.
        assertThat(get(records(b, "workItem") + "/" + recordOfA, b).status()).isEqualTo(404);
        assertThat(get(base(b) + "/items/" + itemOfA, b).status()).isEqualTo(404);
        assertThat(createRecord(b, "workItem", Map.of("title", "Steal", "customer", recordOfA)).status()).isEqualTo(422);
        assertThat(post(base(b) + "/stock/movements", b, Map.of("itemId", itemOfA, "type", "RECEIPT", "quantity", 1))
                .status()).isEqualTo(404);
        assertThat(get(records(b, "workItem"), b).at("/total").asInt()).isZero();
    }

    @Test
    void staffCannotUseOwnerOnlyCapabilities() throws Exception {
        Session owner = register("other");
        Session staff = addMember(owner, "staff");
        assertThat(get(base(staff) + "/members", staff).status()).isEqualTo(403);
        assertThat(get(base(staff) + "/audit", staff).status()).isEqualTo(403);
        assertThat(get(base(staff) + "/config", staff).status()).isEqualTo(403);
        assertThat(post(base(staff) + "/config/template-proposals", staff, Map.of("templateKey", "retail")).status())
                .isEqualTo(403);
        assertThat(post(base(staff) + "/ai/config-proposals", staff, Map.of("request", "add unit Box")).status())
                .isEqualTo(403);
        assertThat(post(base(staff) + "/items", staff, Map.of("sku", "S-1", "name", "x", "unit", "pcs")).status())
                .isEqualTo(403);
        String record = createId(staff, "workItem", Map.of("title", "Staff work"));
        assertThat(call(HttpMethod.DELETE, records(staff, "workItem") + "/" + record, staff.token(), null, null).status())
                .isEqualTo(403);
        assertThat(get(base(owner) + "/audit", owner).body().findValuesAsText("action")).contains("RECORD_CREATED");
    }

    @Test
    void referralCodesAreTrackedAtSignUp() throws Exception {
        Session referrer = register("other");
        String code = get(base(referrer) + "/referrals", referrer).at("/referralCode").asText();
        assertThat(code).hasSize(8);
        register(Map.of("templateKey", "retail", "referralCode", code.toLowerCase(), "businessName", "Referred Shop"));
        Response referrals = get(base(referrer) + "/referrals", referrer);
        assertThat(referrals.at("/referredCount").asInt()).isEqualTo(1);
        assertThat(referrals.at("/referred/0/businessName").asText()).isEqualTo("Referred Shop");
        // An unknown code never blocks sign-up.
        register(Map.of("templateKey", "other", "referralCode", "NOPE1234"));
    }

    @Test
    void publicAiEndpointsWorkWithoutAnAccount() throws Exception {
        Response answer = post("/api/ai/support", null, Map.of("question", "How do staff permissions work?", "language", "hi"));
        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.at("/sources/0").asText()).isEqualTo("staff-access");
        assertThat(answer.at("/answer").asText()).contains("स्टाफ");
        Response printing = post("/api/ai/onboarding/suggest", null,
                Map.of("description", "We do offset printing, flex banners and visiting cards"));
        assertThat(printing.at("/templateKey").asText()).isEqualTo("printing");
    }
}
