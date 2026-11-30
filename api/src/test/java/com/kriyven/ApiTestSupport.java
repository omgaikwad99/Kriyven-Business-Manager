package com.kriyven;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Black-box API test support: every test drives Kriyven only through its public HTTP API, exactly like a client.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class ApiTestSupport {

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected ObjectMapper mapper;

    /** A response: HTTP status + parsed JSON body (or an empty object). */
    public record Response(int status, JsonNode body) {
        public JsonNode at(String pointer) {
            return body.at(pointer);
        }
    }

    /** A logged-in caller. */
    public record Session(String token, UUID userId, UUID businessId) {
    }

    protected static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
    }

    protected Response call(HttpMethod method, String path, String token, Object body, Map<String, String> headers)
            throws Exception {
        MockHttpServletRequestBuilder req = request(method, path).accept(MediaType.APPLICATION_JSON);
        if (token != null) {
            req.header("Authorization", "Bearer " + token);
        }
        if (headers != null) {
            headers.forEach(req::header);
        }
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(body));
        }
        MvcResult result = mvc.perform(req).andReturn();
        String content = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        JsonNode json = content.isBlank() ? mapper.createObjectNode() : mapper.readTree(content);
        return new Response(result.getResponse().getStatus(), json);
    }

    protected Response get(String path, Session s) throws Exception {
        return call(HttpMethod.GET, path, s == null ? null : s.token(), null, null);
    }

    protected Response post(String path, Session s, Object body) throws Exception {
        return call(HttpMethod.POST, path, s == null ? null : s.token(), body, null);
    }

    protected Response patch(String path, Session s, Object body) throws Exception {
        return call(HttpMethod.PATCH, path, s.token(), body, null);
    }

    protected Session register(String templateKey) throws Exception {
        return register(Map.of("templateKey", templateKey));
    }

    protected Session register(Map<String, Object> extra) throws Exception {
        ObjectNode body = mapper.createObjectNode()
                .put("email", unique("owner"))
                .put("password", "correct-horse-battery")
                .put("displayName", "Test Owner")
                .put("businessName", "Test Business");
        body.setAll((ObjectNode) mapper.valueToTree(extra));
        Response r = post("/api/auth/register", null, body);
        if (r.status() != 201) {
            throw new AssertionError("register failed: " + r.status() + " " + r.body());
        }
        return new Session(r.at("/token").asText(), UUID.fromString(r.at("/user/id").asText()),
                UUID.fromString(r.at("/business/id").asText()));
    }

    /** Adds a member with the given role and returns their logged-in session. */
    protected Session addMember(Session owner, String role) throws Exception {
        String email = unique(role);
        Response added = post(base(owner) + "/members", owner,
                Map.of("email", email, "displayName", "Member " + role, "password", "member-pass-123", "role", role));
        if (added.status() != 201) {
            throw new AssertionError("add member failed: " + added.status() + " " + added.body());
        }
        Response login = post("/api/auth/login", null, Map.of("email", email, "password", "member-pass-123"));
        return new Session(login.at("/token").asText(), UUID.fromString(login.at("/user/id").asText()), owner.businessId());
    }

    protected static String base(Session s) {
        return "/api/businesses/" + s.businessId();
    }

    protected static String records(Session s, String entity) {
        return base(s) + "/entities/" + entity + "/records";
    }

    protected Response createRecord(Session s, String entity, Map<String, ?> data) throws Exception {
        return post(records(s, entity), s, Map.of("data", data));
    }

    protected String createId(Session s, String entity, Map<String, ?> data) throws Exception {
        Response r = createRecord(s, entity, data);
        if (r.status() != 201) {
            throw new AssertionError("create " + entity + " failed: " + r.status() + " " + r.body());
        }
        return r.at("/id").asText();
    }

    protected Response transition(Session s, String entity, String id, String to) throws Exception {
        return post(records(s, entity) + "/" + id + "/transitions", s, Map.of("to", to));
    }

    /** Proposes and approves a configuration exactly as an owner would through the API. */
    protected Response applyConfig(Session owner, JsonNode config, String summary) throws Exception {
        Response proposal = post(base(owner) + "/config/proposals", owner,
                Map.of("config", config, "summary", summary));
        if (proposal.status() != 201) {
            throw new AssertionError("proposal failed: " + proposal.status() + " " + proposal.body());
        }
        int version = proposal.at("/proposal/version").asInt();
        Response approved = post(base(owner) + "/config/proposals/" + version + "/approve", owner, null);
        if (approved.status() != 200) {
            throw new AssertionError("approve failed: " + approved.status() + " " + approved.body());
        }
        return proposal;
    }

    protected JsonNode resource(String path) throws IOException {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return mapper.readTree(in);
        }
    }
}
