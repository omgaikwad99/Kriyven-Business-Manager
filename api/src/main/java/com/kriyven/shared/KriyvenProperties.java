package com.kriyven.shared;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("kriyven")
public record KriyvenProperties(Security security, Cors cors, RateLimit rateLimit, Ai ai, Demo demo, App app,
                                Messaging messaging, Payments payments, Billing billing, Platform platform) {

    public KriyvenProperties {
        app = app == null ? new App(null, null) : app;
        messaging = messaging == null ? new Messaging(null, null, null, null) : messaging;
        payments = payments == null ? new Payments(null, null) : payments;
        billing = billing == null ? new Billing(null) : billing;
        platform = platform == null ? new Platform(null) : platform;
    }

    public record Security(String jwtSecret, Duration tokenTtl) {
    }

    public record Cors(List<String> allowedOrigins) {
    }

    public record RateLimit(int publicPerMinute, int aiPerMinute) {
    }

    public record Ai(String provider, OpenAi openai) {
        public record OpenAi(String apiKey, String model, String transcribeModel, String baseUrl, Duration timeout) {
        }
    }

    public record Demo(boolean seed) {
    }

    /** publicUrl is used in links sent by email/SMS/WhatsApp; encryptionKey (base64, 32 bytes) protects stored secrets. */
    public record App(String publicUrl, String encryptionKey) {
        public String baseUrl() {
            String url = publicUrl == null || publicUrl.isBlank() ? "http://localhost:5173" : publicUrl.trim();
            return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        }
    }

    public record Messaging(String emailProvider, String emailFrom, String phoneProvider, Twilio twilio) {
        public Messaging {
            emailProvider = emailProvider == null || emailProvider.isBlank() ? "log" : emailProvider;
            phoneProvider = phoneProvider == null || phoneProvider.isBlank() ? "log" : phoneProvider;
            twilio = twilio == null ? new Twilio(null, null, null, null, null, null, null) : twilio;
        }

        public record Twilio(String accountSid, String authToken, String smsFrom, String messagingServiceSid,
                             String whatsappFrom, String whatsappContentSid, String baseUrl) {
        }
    }

    public record Payments(String provider, Razorpay razorpay) {
        public Payments {
            provider = provider == null || provider.isBlank() ? "mock" : provider;
            razorpay = razorpay == null ? new Razorpay(null, null, null, null) : razorpay;
        }

        /** Platform (Kriyven's own) Razorpay account, used for subscription billing. */
        public record Razorpay(String keyId, String keySecret, String webhookSecret, String baseUrl) {
        }
    }

    public record Billing(List<Plan> plans) {
        public Billing {
            plans = plans == null ? List.of() : plans;
        }

        /** maxRecordsPerMonth null = unlimited. razorpayPlanId is created in the Razorpay dashboard for paid plans. */
        public record Plan(String key, String name, BigDecimal priceInr, int maxUsers, Integer maxRecordsPerMonth,
                           String razorpayPlanId) {
        }
    }

    public record Platform(List<String> admins) {
        public Platform {
            admins = admins == null ? List.of() : admins;
        }
    }
}
