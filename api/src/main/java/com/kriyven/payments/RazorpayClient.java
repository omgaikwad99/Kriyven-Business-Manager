package com.kriyven.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.shared.ApiException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** Minimal Razorpay REST client (payment links and subscriptions). Amounts are sent in paise. */
public class RazorpayClient {

    public record Link(String id, String url) {
    }

    private final RestClient http;
    private final ObjectMapper mapper;

    public RazorpayClient(RestClient.Builder builder, ObjectMapper mapper, String baseUrl, String keyId, String keySecret) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(20));
        String auth = Base64.getEncoder().encodeToString((keyId + ":" + keySecret).getBytes(StandardCharsets.UTF_8));
        this.http = builder.clone()
                .baseUrl(baseUrl == null || baseUrl.isBlank() ? "https://api.razorpay.com" : baseUrl)
                .requestFactory(factory)
                .defaultHeader("Authorization", "Basic " + auth)
                .build();
        this.mapper = mapper;
    }

    public static long paise(BigDecimal rupees) {
        return rupees.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
    }

    public Link createPaymentLink(String referenceId, BigDecimal amount, String description, String customerName,
                                  String phone, String email, String callbackUrl, Map<String, String> notes) {
        ObjectNode body = mapper.createObjectNode();
        body.put("amount", paise(amount));
        body.put("currency", "INR");
        body.put("accept_partial", false);
        body.put("reference_id", referenceId);
        body.put("description", description.length() > 2048 ? description.substring(0, 2048) : description);
        ObjectNode customer = body.putObject("customer");
        customer.put("name", customerName);
        if (phone != null) {
            customer.put("contact", phone);
        }
        if (email != null) {
            customer.put("email", email);
        }
        body.putObject("notify").put("sms", false).put("email", false);
        body.put("reminder_enable", false);
        if (callbackUrl != null) {
            body.put("callback_url", callbackUrl);
            body.put("callback_method", "get");
        }
        ObjectNode n = body.putObject("notes");
        notes.forEach(n::put);
        JsonNode response = post("/v1/payment_links", body);
        return new Link(response.path("id").asText(), response.path("short_url").asText());
    }

    public Link createSubscription(String planId, Map<String, String> notes) {
        ObjectNode body = mapper.createObjectNode();
        body.put("plan_id", planId);
        body.put("total_count", 120);
        body.put("quantity", 1);
        body.put("customer_notify", 1);
        ObjectNode n = body.putObject("notes");
        notes.forEach(n::put);
        JsonNode response = post("/v1/subscriptions", body);
        return new Link(response.path("id").asText(), response.path("short_url").asText());
    }

    public void cancelSubscriptionAtCycleEnd(String subscriptionId) {
        ObjectNode body = mapper.createObjectNode();
        body.put("cancel_at_cycle_end", 1);
        post("/v1/subscriptions/" + subscriptionId + "/cancel", body);
    }

    private JsonNode post(String path, ObjectNode body) {
        try {
            JsonNode response = http.post().uri(path).contentType(MediaType.APPLICATION_JSON).body(body)
                    .retrieve().body(JsonNode.class);
            if (response == null || !response.hasNonNull("id")) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "PAYMENT_PROVIDER_ERROR", "Razorpay returned an unexpected response");
            }
            return response;
        } catch (RestClientResponseException e) {
            String reason = "";
            try {
                reason = mapper.readTree(e.getResponseBodyAsString()).path("error").path("description").asText("");
            } catch (Exception ignored) {
                // keep the generic message
            }
            throw new ApiException(HttpStatus.BAD_GATEWAY, "PAYMENT_PROVIDER_ERROR",
                    "Razorpay rejected the request" + (reason.isBlank() ? "" : ": " + reason));
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "PAYMENT_PROVIDER_ERROR", "Razorpay could not be reached");
        }
    }
}
