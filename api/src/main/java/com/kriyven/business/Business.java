package com.kriyven.business;

import java.time.Instant;
import java.util.UUID;

public record Business(UUID id, String name, String businessType, String currency, String timezone,
                       String referralCode, UUID referredBy, Instant createdAt) {
}
