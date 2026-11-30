package com.kriyven.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.FieldIssue;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Strict (allowlist) conversion between JSON and {@link BusinessConfig}. Unknown properties are rejected. */
@Component
public class ConfigCodec {

    public static final int MAX_BYTES = 256 * 1024;

    private final ObjectMapper mapper;
    private final ObjectReader strictReader;

    public ConfigCodec(ObjectMapper mapper) {
        this.mapper = mapper;
        this.strictReader = mapper.readerFor(BusinessConfig.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    public static ApiException invalid(List<FieldIssue> errors) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "CONFIG_INVALID", "Configuration is invalid", errors);
    }

    public BusinessConfig parse(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw invalid(List.of(new FieldIssue("$", "Configuration must be a JSON object")));
        }
        try {
            if (mapper.writeValueAsBytes(node).length > MAX_BYTES) {
                throw invalid(List.of(new FieldIssue("$", "Configuration is larger than 256 KB")));
            }
            return strictReader.readValue(node);
        } catch (UnrecognizedPropertyException e) {
            throw invalid(List.of(new FieldIssue(path(e), "Unknown property '" + e.getPropertyName() + "'")));
        } catch (JsonMappingException e) {
            throw invalid(List.of(new FieldIssue(path(e), "Invalid value type")));
        } catch (IOException e) {
            throw invalid(List.of(new FieldIssue("$", "Configuration could not be read")));
        }
    }

    public BusinessConfig parse(String json) {
        try {
            return parse(mapper.readTree(json));
        } catch (JsonProcessingException e) {
            throw invalid(List.of(new FieldIssue("$", "Configuration is not valid JSON")));
        }
    }

    public String write(BusinessConfig config) {
        try {
            return mapper.writeValueAsString(config);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize configuration", e);
        }
    }

    public JsonNode tree(BusinessConfig config) {
        return mapper.valueToTree(config);
    }

    private static String path(JsonMappingException e) {
        StringBuilder sb = new StringBuilder();
        for (JsonMappingException.Reference ref : e.getPath()) {
            if (ref.getFieldName() != null) {
                if (!sb.isEmpty()) {
                    sb.append('.');
                }
                sb.append(ref.getFieldName());
            } else if (ref.getIndex() >= 0) {
                sb.append('[').append(ref.getIndex()).append(']');
            }
        }
        return sb.isEmpty() ? "$" : sb.toString();
    }
}
