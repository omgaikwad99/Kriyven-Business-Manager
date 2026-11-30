package com.kriyven.records;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.UUID;

public record RecordRow(UUID id, UUID businessId, String entityKey, String stage, ObjectNode data, int version,
                        UUID createdBy, UUID updatedBy, Instant createdAt, Instant updatedAt, String idempotencyKey) {

    public RecordRow withData(ObjectNode newData) {
        return new RecordRow(id, businessId, entityKey, stage, newData, version, createdBy, updatedBy, createdAt,
                updatedAt, idempotencyKey);
    }
}
