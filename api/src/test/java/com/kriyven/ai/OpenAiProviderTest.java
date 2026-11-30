package com.kriyven.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kriyven.ai.AiProvider.AiUnavailableException;
import com.kriyven.ai.AiProvider.ConfigurationRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class OpenAiProviderTest {

    private static final String URL = "https://api.openai.test/v1/chat/completions";
    private final ObjectMapper mapper = new ObjectMapper();
    private MockRestServiceServer server;
    private OpenAiProvider provider;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.test")
                .defaultHeader("Authorization", "Bearer test-key");
        server = MockRestServiceServer.bindTo(builder).build();
        provider = new OpenAiProvider(builder.build(), mapper, "test-model", "SCHEMA DOC");
    }

    private String message(Map<String, Object> message) throws Exception {
        return mapper.writeValueAsString(Map.of("choices", List.of(Map.of("message", message))));
    }

    @Test
    void sendsAJsonModeChatCompletionAndReturnsTheParsedObject() throws Exception {
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer test-key"))
                .andExpect(jsonPath("$.model").value("test-model"))
                .andExpect(jsonPath("$.response_format.type").value("json_object"))
                .andExpect(jsonPath("$.messages[0].content").value(containsString("SCHEMA DOC")))
                .andExpect(jsonPath("$.messages[1].content").value(containsString("We are a bakery")))
                .andRespond(withSuccess(message(Map.of("content", "{\"templateKey\":null,\"rationale\":\"ok\",\"config\":{}}")),
                        MediaType.APPLICATION_JSON));

        JsonNode out = provider.proposeConfiguration(new ConfigurationRequest("We are a bakery", "en", null, List.of()));

        assertThat(out.path("rationale").asText()).isEqualTo("ok");
        server.verify();
    }

    @Test
    void readsReceiptPhotosWithVisionInput() throws Exception {
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.response_format.type").value("json_object"))
                .andExpect(jsonPath("$.messages[1].content[1].type").value("image_url"))
                .andExpect(jsonPath("$.messages[1].content[1].image_url.url").value(containsString("data:image/jpeg;base64,")))
                .andRespond(withSuccess(message(Map.of("content", "{\"supplierName\":\"Shree Traders\",\"lines\":[]}")),
                        MediaType.APPLICATION_JSON));

        JsonNode out = provider.extractInvoice(new AiProvider.DocumentInput("image/jpeg", new byte[]{1, 2, 3}, "bill.jpg"));

        assertThat(out.path("supplierName").asText()).isEqualTo("Shree Traders");
        server.verify();
    }

    @Test
    void assistantRunsToolCallsAndAnswersFromTheirResults() throws Exception {
        Map<String, Object> toolCall = Map.of("role", "assistant", "content", "",
                "tool_calls", List.of(Map.of("id", "call_1", "type", "function",
                        "function", Map.of("name", "get_dues", "arguments", "{\"direction\":\"receivable\"}"))));
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.tools[0].function.name").value("get_dues"))
                .andRespond(withSuccess(message(toolCall), MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.messages[3].role").value("tool"))
                .andExpect(jsonPath("$.messages[3].tool_call_id").value("call_1"))
                .andExpect(jsonPath("$.messages[3].content").value(containsString("Ravi owes Rs 500")))
                .andRespond(withSuccess(message(Map.of("role", "assistant", "content", "Ravi owes you Rs 500.")),
                        MediaType.APPLICATION_JSON));

        List<String> calls = new java.util.ArrayList<>();
        AiProvider.AssistantReply reply = provider.assist("What are my dues?", "en",
                List.of(new AiProvider.ToolSpec("get_dues", "dues", mapper.createObjectNode().put("type", "object"))),
                (name, args) -> {
                    calls.add(name + ":" + args.path("direction").asText());
                    return new AiProvider.ToolResult("Ravi owes Rs 500", mapper.createObjectNode());
                });

        assertThat(reply.answer()).isEqualTo("Ravi owes you Rs 500.");
        assertThat(calls).containsExactly("get_dues:receivable");
        server.verify();
    }

    @Test
    void serverErrorsRefusalsAndNonJsonBecomeAiUnavailable() throws Exception {
        server.expect(requestTo(URL)).andRespond(withServerError());
        assertThatThrownBy(() -> provider.answerSupport("hi", "en")).isInstanceOf(AiUnavailableException.class);

        server.reset();
        server.expect(requestTo(URL)).andRespond(withSuccess(message(Map.of("refusal", "no")), MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> provider.answerSupport("hi", "en")).isInstanceOf(AiUnavailableException.class);

        server.reset();
        server.expect(requestTo(URL)).andRespond(withSuccess(message(Map.of("content", "not json")), MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> provider.answerSupport("hi", "en")).isInstanceOf(AiUnavailableException.class);
    }
}
