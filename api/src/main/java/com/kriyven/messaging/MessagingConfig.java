package com.kriyven.messaging;

import com.kriyven.messaging.OutboxService.Channel;
import com.kriyven.messaging.OutboxService.Message;
import com.kriyven.shared.KriyvenProperties;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.EnumSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/** Chooses message senders from configuration. "log" senders deliver nothing (development and tests). */
@Configuration
@EnableScheduling
public class MessagingConfig {

    private static final Logger log = LoggerFactory.getLogger(MessagingConfig.class);

    @Bean
    MessageSender emailSender(KriyvenProperties properties, ObjectProvider<JavaMailSender> mail) {
        var m = properties.messaging();
        if ("smtp".equals(m.emailProvider())) {
            return new SmtpSender(mail.getObject(), m.emailFrom());
        }
        requireLog("KRIYVEN_EMAIL_PROVIDER", m.emailProvider());
        return new LogSender(EnumSet.of(Channel.EMAIL));
    }

    @Bean
    MessageSender phoneSender(KriyvenProperties properties, RestClient.Builder builder) {
        var m = properties.messaging();
        if ("twilio".equals(m.phoneProvider())) {
            return new TwilioSender(m.twilio(), builder);
        }
        requireLog("KRIYVEN_PHONE_PROVIDER", m.phoneProvider());
        return new LogSender(EnumSet.of(Channel.SMS, Channel.WHATSAPP));
    }

    private static void requireLog(String name, String value) {
        if (!"log".equals(value)) {
            throw new IllegalStateException(name + " must be 'log' or a supported provider, was '" + value + "'");
        }
    }

    /** Development sender: records the message as sent and logs it. Never use in production. */
    static final class LogSender implements MessageSender {
        private final Set<Channel> channels;

        LogSender(Set<Channel> channels) {
            this.channels = channels;
        }

        @Override
        public String provider() {
            return "log";
        }

        @Override
        public Set<Channel> channels() {
            return channels;
        }

        @Override
        public void send(Message m) {
            log.info("[log {} - not delivered] to={} subject={} body={}", m.channel(), m.recipient(), m.subject(), m.body());
        }
    }

    static final class SmtpSender implements MessageSender {
        private final JavaMailSender mail;
        private final String from;

        SmtpSender(JavaMailSender mail, String from) {
            this.mail = mail;
            this.from = from;
        }

        @Override
        public String provider() {
            return "smtp";
        }

        @Override
        public Set<Channel> channels() {
            return EnumSet.of(Channel.EMAIL);
        }

        @Override
        public void send(Message m) throws Exception {
            MimeMessage mime = mail.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mime, false, StandardCharsets.UTF_8.name());
            helper.setFrom(new InternetAddress(from));
            helper.setTo(m.recipient());
            helper.setSubject(m.subject() == null ? "Kriyven" : m.subject());
            helper.setText(m.body(), false);
            mail.send(mime);
        }
    }

    /** Twilio Messages API for SMS and WhatsApp (form-encoded POST, basic auth). */
    static final class TwilioSender implements MessageSender {
        private final KriyvenProperties.Messaging.Twilio cfg;
        private final RestClient http;

        TwilioSender(KriyvenProperties.Messaging.Twilio cfg, RestClient.Builder builder) {
            if (blank(cfg.accountSid()) || blank(cfg.authToken())) {
                throw new IllegalStateException("KRIYVEN_TWILIO_ACCOUNT_SID and KRIYVEN_TWILIO_AUTH_TOKEN are required for twilio");
            }
            this.cfg = cfg;
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(10_000);
            factory.setReadTimeout(20_000);
            String basic = Base64.getEncoder().encodeToString((cfg.accountSid() + ":" + cfg.authToken())
                    .getBytes(StandardCharsets.UTF_8));
            this.http = builder.clone().baseUrl(blank(cfg.baseUrl()) ? "https://api.twilio.com" : cfg.baseUrl())
                    .requestFactory(factory).defaultHeader("Authorization", "Basic " + basic).build();
        }

        @Override
        public String provider() {
            return "twilio";
        }

        @Override
        public Set<Channel> channels() {
            return EnumSet.of(Channel.SMS, Channel.WHATSAPP);
        }

        @Override
        public void send(Message m) {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            if (m.channel() == Channel.WHATSAPP) {
                if (blank(cfg.whatsappFrom())) {
                    throw new IllegalStateException("KRIYVEN_TWILIO_WHATSAPP_FROM is not set");
                }
                form.add("To", "whatsapp:" + m.recipient());
                form.add("From", cfg.whatsappFrom().startsWith("whatsapp:") ? cfg.whatsappFrom() : "whatsapp:" + cfg.whatsappFrom());
                if (!blank(cfg.whatsappContentSid())) {
                    form.add("ContentSid", cfg.whatsappContentSid());
                    form.add("ContentVariables", "{\"1\":" + jsonString(m.body()) + "}");
                } else {
                    form.add("Body", m.body());
                }
            } else {
                form.add("To", m.recipient());
                if (!blank(cfg.messagingServiceSid())) {
                    form.add("MessagingServiceSid", cfg.messagingServiceSid());
                } else if (!blank(cfg.smsFrom())) {
                    form.add("From", cfg.smsFrom());
                } else {
                    throw new IllegalStateException("Set KRIYVEN_TWILIO_SMS_FROM or KRIYVEN_TWILIO_MESSAGING_SERVICE_SID");
                }
                form.add("Body", m.body());
            }
            http.post().uri("/2010-04-01/Accounts/{sid}/Messages.json", cfg.accountSid())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve().toBodilessEntity();
        }

        private static boolean blank(String s) {
            return s == null || s.isBlank();
        }

        static String jsonString(String s) {
            StringBuilder sb = new StringBuilder("\"");
            for (char c : s.toCharArray()) {
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> sb.append(c < 0x20 ? String.format("\\u%04x", (int) c) : String.valueOf(c));
                }
            }
            return sb.append('"').toString();
        }
    }
}
