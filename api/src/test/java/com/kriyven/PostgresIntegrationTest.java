package com.kriyven;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Runs the Flyway migrations and core flows against real PostgreSQL. Skipped automatically when Docker is not
 * available (e.g. on a laptop without Docker running); CI runs it.
 */
@Testcontainers(disabledWithoutDocker = true)
class PostgresIntegrationTest extends ApiTestSupport {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void migrationsAndCoreFlowsWorkOnPostgres() throws Exception {
        Session owner = register("construction");
        String project = createId(owner, "project", Map.of("name", "PG project", "budget", 500000));
        createId(owner, "siteExpense", Map.of("description", "Labour", "project", project, "amount", 1234.5,
                "spentOn", "2026-11-01"));
        assertThat(get(records(owner, "project") + "/" + project, owner).at("/data/variance").decimalValue())
                .isEqualByComparingTo("498765.50");

        String item = post(base(owner) + "/items", owner, Map.of("sku", "PG-1", "name", "Sand", "unit", "brass"))
                .at("/id").asText();
        Map<String, String> key = Map.of("Idempotency-Key", "pg-receipt");
        Map<String, Object> body = Map.of("itemId", item, "type", "RECEIPT", "quantity", 2.25);
        call(org.springframework.http.HttpMethod.POST, base(owner) + "/stock/movements", owner.token(), body, key);
        call(org.springframework.http.HttpMethod.POST, base(owner) + "/stock/movements", owner.token(), body, key);
        assertThat(get(base(owner) + "/items/" + item, owner).at("/balance").decimalValue()).isEqualByComparingTo("2.25");

        Session other = register("other");
        assertThat(get(records(owner, "project") + "/" + project, other).status()).isEqualTo(404);
    }
}
