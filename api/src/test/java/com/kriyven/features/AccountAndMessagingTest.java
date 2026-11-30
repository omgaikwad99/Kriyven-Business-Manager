package com.kriyven.features;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.messaging.OutboxService.Channel;
import com.kriyven.messaging.OutboxService.Message;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Email verification, password reset and email/SMS/WhatsApp notifications through the outbox. */
class AccountAndMessagingTest extends FeatureTestSupport {

    @Test
    void newOwnersVerifyTheirEmailWithAOneTimeLink() throws Exception {
        Session owner = register("other");
        String email = email(owner);
        assertThat(get("/api/auth/me", owner).at("/user/emailVerified").asBoolean()).isFalse();
        List<Message> sent = messagesTo(email);
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).channel()).isEqualTo(Channel.EMAIL);
        String token = tokenFrom(sent.get(0).body(), "token");
        assertThat(sent.get(0).body()).contains("https://app.example.test/verify-email?token=");

        assertThat(post("/api/auth/verify-email/confirm", null, Map.of("token", token)).status()).isEqualTo(204);
        assertThat(get("/api/auth/me", owner).at("/user/emailVerified").asBoolean()).isTrue();
        Response reused = post("/api/auth/verify-email/confirm", null, Map.of("token", token));
        assertThat(reused.status()).isEqualTo(422);
        assertThat(reused.at("/code").asText()).isEqualTo("TOKEN_INVALID");
    }

    @Test
    void passwordResetChangesPasswordAndSignsOutOldSessions() throws Exception {
        Session owner = register("other");
        String email = email(owner);
        assertThat(post("/api/auth/password-reset/request", null, Map.of("email", email)).status()).isEqualTo(202);
        Message reset = messagesTo(email).stream().filter(m -> m.subject().contains("Reset")).findFirst().orElseThrow();
        String token = tokenFrom(reset.body(), "token");

        assertThat(post("/api/auth/password-reset/confirm", null, Map.of("token", token, "password", "brand-new-pass-1"))
                .status()).isEqualTo(204);
        assertThat(get("/api/auth/me", owner).status()).as("old token revoked").isEqualTo(401);
        assertThat(post("/api/auth/login", null, Map.of("email", email, "password", "correct-horse-battery")).status())
                .isEqualTo(401);
        Response login = post("/api/auth/login", null, Map.of("email", email, "password", "brand-new-pass-1"));
        assertThat(login.status()).isEqualTo(200);
        assertThat(login.at("/user/emailVerified").asBoolean()).as("reset link proves the address").isTrue();
        assertThat(post("/api/auth/password-reset/confirm", null, Map.of("token", token, "password", "another-pass-2"))
                .status()).isEqualTo(422);

        // Unknown addresses get the same answer and nothing is sent (no account enumeration).
        String nobody = unique("nobody");
        assertThat(post("/api/auth/password-reset/request", null, Map.of("email", nobody)).status()).isEqualTo(202);
        assertThat(messagesTo(nobody)).isEmpty();
    }

    @Test
    void automationsCanNotifyMembersAndMessageCustomersOnEveryChannel() throws Exception {
        Session owner = register("other");
        assertThat(patch("/api/auth/me", owner, Map.of("phone", "98765 11111")).at("/user/phone").asText())
                .isEqualTo("+919876511111");

        ObjectNode config = (ObjectNode) get(base(owner) + "/workspace", owner).at("/config");
        ArrayNode automations = config.withArray("automations");
        ObjectNode a = automations.addObject();
        a.put("key", "welcome").put("label", "Welcome new customers");
        a.putObject("trigger").put("type", "recordCreated").put("entity", "customer");
        ArrayNode actions = a.putArray("actions");
        actions.addObject().put("type", "notify").put("message", "New customer {{name}}")
                .<ObjectNode>set("roles", mapper.valueToTree(List.of("OWNER")))
                .set("channels", mapper.valueToTree(List.of("sms", "email")));
        actions.addObject().put("type", "sendMessage").put("channel", "whatsapp").put("to", "phone")
                .put("message", "Welcome to Test Business, {{name}}!");
        applyConfig(owner, config, "Welcome messages");

        createId(owner, "customer", Map.of("name", "Asha", "phone", "90000 00001"));
        assertThat(messagesTo("+919000000001")).singleElement().satisfies(m -> {
            assertThat(m.channel()).isEqualTo(Channel.WHATSAPP);
            assertThat(m.body()).isEqualTo("Welcome to Test Business, Asha!");
        });
        assertThat(messagesTo("+919876511111")).singleElement()
                .satisfies(m -> assertThat(m.body()).isEqualTo("New customer Asha"));
        assertThat(messagesTo(email(owner))).anySatisfy(m -> assertThat(m.body()).isEqualTo("New customer Asha"));

        // No phone on the record → nothing is queued for that customer, and the record is still saved.
        assertThat(createRecord(owner, "customer", Map.of("name", "No Phone")).status()).isEqualTo(201);

        // Delivery happens asynchronously; the log sender marks messages as sent.
        outbox.dispatchDue();
        assertThat(messagesTo("+919000000001").get(0).status()).isEqualTo("SENT");
        Response log = get(base(owner) + "/messages", owner);
        assertThat(log.status()).isEqualTo(200);
        assertThat(log.body().toString()).contains("WHATSAPP").doesNotContain("Welcome to Test Business");
        Session staff = addMember(owner, "staff");
        assertThat(get(base(staff) + "/messages", staff).status()).isEqualTo(403);
    }

    @Test
    void messageActionsAreValidatedLikeAnyOtherConfiguration() throws Exception {
        Session owner = register("other");
        ObjectNode config = (ObjectNode) get(base(owner) + "/workspace", owner).at("/config");
        ObjectNode a = config.withArray("automations").addObject();
        a.put("key", "bad").put("label", "Bad");
        a.putObject("trigger").put("type", "recordCreated").put("entity", "customer");
        a.putArray("actions").addObject().put("type", "sendMessage").put("channel", "telegram").put("to", "nonexistent")
                .put("message", "Hi");
        Response r = post(base(owner) + "/config/proposals", owner, Map.of("config", config, "summary", "bad"));
        assertThat(r.status()).isEqualTo(422);
        assertThat(r.body().toString()).contains(".channel").contains(".to");
    }
}
