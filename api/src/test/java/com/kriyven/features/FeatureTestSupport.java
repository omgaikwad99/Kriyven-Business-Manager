package com.kriyven.features;

import com.fasterxml.jackson.databind.JsonNode;
import com.kriyven.ApiTestSupport;
import com.kriyven.invoicing.Gst;
import com.kriyven.messaging.OutboxService;
import com.kriyven.messaging.OutboxService.Message;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/** Helpers shared by the business-feature tests (uploads, outbox inspection, fictional GSTINs). */
abstract class FeatureTestSupport extends ApiTestSupport {

    @Autowired
    protected OutboxService outbox;

    protected Response upload(Session s, String path, String part, String fileName, String contentType, byte[] bytes,
                              Map<String, String> params) throws Exception {
        var req = MockMvcRequestBuilders.multipart(path)
                .file(new MockMultipartFile(part, fileName, contentType, bytes))
                .header("Authorization", "Bearer " + s.token());
        if (params != null) {
            params.forEach(req::param);
        }
        MvcResult result = mvc.perform(req).andReturn();
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return new Response(result.getResponse().getStatus(),
                content.isBlank() ? mapper.createObjectNode() : mapper.readTree(content));
    }

    protected Response put(String path, Session s, Object body) throws Exception {
        return call(HttpMethod.PUT, path, s == null ? null : s.token(), body, null);
    }

    protected Response postWithKey(String path, Session s, Object body, String key) throws Exception {
        return call(HttpMethod.POST, path, s.token(), body, Map.of("Idempotency-Key", key));
    }

    /** Fictional, checksum-valid GSTIN for the given state code. */
    protected static String gstin(String stateCode, String pan) {
        String first14 = stateCode + pan + "1Z";
        return first14 + Gst.checksum(first14);
    }

    protected List<Message> messagesTo(String recipient) {
        return outbox.toRecipient(recipient);
    }

    protected static String tokenFrom(String body, String param) {
        Matcher m = Pattern.compile(param + "=([A-Za-z0-9_%\\-]+)").matcher(body);
        if (!m.find()) {
            throw new AssertionError("no " + param + " in: " + body);
        }
        return java.net.URLDecoder.decode(m.group(1), StandardCharsets.UTF_8);
    }

    protected String email(Session s) throws Exception {
        return get("/api/auth/me", s).at("/user/email").asText();
    }

    protected String itemId(Session s, String sku, String name, String unit) throws Exception {
        Response r = post(base(s) + "/items", s, Map.of("sku", sku, "name", name, "unit", unit));
        if (r.status() != 201) {
            throw new AssertionError("item failed: " + r.status() + " " + r.body());
        }
        return r.at("/id").asText();
    }

    protected JsonNode item(Session s, String id) throws Exception {
        return get(base(s) + "/items/" + id, s).body();
    }
}
