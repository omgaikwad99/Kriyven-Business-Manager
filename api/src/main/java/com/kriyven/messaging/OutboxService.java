package com.kriyven.messaging;

import com.kriyven.shared.Db;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Transactional outbox for email, SMS and WhatsApp. Messages are written in the same transaction as the business
 * change, then delivered asynchronously with retries, so a slow or failing provider never blocks or breaks a request.
 */
@Service
public class OutboxService {

    public enum Channel { EMAIL, SMS, WHATSAPP }

    public record Message(UUID id, UUID businessId, Channel channel, String recipient, String subject, String body,
                          String status, String provider, int attempts, String lastError, Instant createdAt,
                          Instant sentAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(OutboxService.class);
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final int MAX_ATTEMPTS = 5;
    private static final RowMapper<Message> MAPPER = (rs, i) -> new Message(Db.uuid(rs, "id"), Db.uuid(rs, "business_id"),
            Channel.valueOf(rs.getString("channel")), rs.getString("recipient"), rs.getString("subject"),
            rs.getString("body"), rs.getString("status"), rs.getString("provider"), rs.getInt("attempts"),
            rs.getString("last_error"), Db.instant(rs, "created_at"), Db.instant(rs, "sent_at"));

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Map<Channel, MessageSender> senders = new EnumMap<>(Channel.class);

    public OutboxService(JdbcClient jdbc, Clock clock, List<MessageSender> senders) {
        this.jdbc = jdbc;
        this.clock = clock;
        for (MessageSender s : senders) {
            for (Channel c : s.channels()) {
                this.senders.put(c, s);
            }
        }
    }

    /** Normalizes Indian-style numbers to E.164: 10 digits get +91; '+' prefixed numbers are kept. */
    public static String normalizePhone(String raw) {
        if (raw == null) {
            return null;
        }
        String digits = raw.replaceAll("[^0-9+]", "");
        if (digits.startsWith("+")) {
            String rest = digits.substring(1).replace("+", "");
            return rest.length() >= 8 && rest.length() <= 15 ? "+" + rest : null;
        }
        if (digits.startsWith("0")) {
            digits = digits.substring(1);
        }
        if (digits.length() == 10) {
            return "+91" + digits;
        }
        if (digits.length() == 12 && digits.startsWith("91")) {
            return "+" + digits;
        }
        return null;
    }

    public static String normalizeEmail(String raw) {
        return raw != null && EMAIL.matcher(raw.trim()).matches() ? raw.trim().toLowerCase(Locale.ROOT) : null;
    }

    /** Returns null (and queues nothing) when the recipient is not a valid address for the channel. */
    public UUID enqueue(UUID businessId, Channel channel, String recipient, String subject, String body) {
        String to = channel == Channel.EMAIL ? normalizeEmail(recipient) : normalizePhone(recipient);
        if (to == null || body == null || body.isBlank()) {
            return null;
        }
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        jdbc.sql("""
                        insert into outbound_messages (id, business_id, channel, recipient, subject, body, status, attempts,
                                                       next_attempt_at, created_at)
                        values (?, ?, ?, ?, ?, ?, 'QUEUED', 0, ?, ?)""")
                .params(id, businessId, channel.name(), to, truncate(subject, 200), truncate(body, 2000), Db.ts(now), Db.ts(now))
                .update();
        return id;
    }

    @Scheduled(fixedDelayString = "${kriyven.messaging.dispatch-interval:PT5S}", initialDelayString = "PT10S")
    public void dispatchScheduled() {
        dispatchDue();
    }

    /** Delivers due messages. Single-instance pilot design; use row locking (SKIP LOCKED) when scaling out. */
    public synchronized int dispatchDue() {
        List<Message> due = jdbc.sql("""
                        select * from outbound_messages where status = 'QUEUED' and next_attempt_at <= ?
                        order by created_at limit 50""")
                .param(Db.ts(clock.instant())).query(MAPPER).list();
        int sent = 0;
        for (Message m : due) {
            MessageSender sender = senders.get(m.channel());
            int attempts = m.attempts() + 1;
            try {
                if (sender == null) {
                    throw new IllegalStateException("No sender configured for " + m.channel());
                }
                sender.send(m);
                jdbc.sql("update outbound_messages set status = 'SENT', provider = ?, attempts = ?, sent_at = ?, last_error = null where id = ?")
                        .params(sender.provider(), attempts, Db.ts(clock.instant()), m.id()).update();
                sent++;
            } catch (Exception e) {
                String error = truncate(e.getClass().getSimpleName() + ": " + e.getMessage(), 300);
                boolean giveUp = attempts >= MAX_ATTEMPTS;
                Instant next = clock.instant().plus(Duration.ofMinutes((long) Math.pow(2, attempts)));
                jdbc.sql("""
                                update outbound_messages set status = ?, provider = ?, attempts = ?, next_attempt_at = ?, last_error = ?
                                where id = ?""")
                        .params(giveUp ? "FAILED" : "QUEUED", sender == null ? null : sender.provider(), attempts,
                                Db.ts(next), error, m.id())
                        .update();
                log.warn("Delivery of {} message {} failed (attempt {}): {}", m.channel(), m.id(), attempts, error);
            }
        }
        return sent;
    }

    public List<Message> recent(UUID businessId, int limit) {
        if (businessId == null) {
            return jdbc.sql("select * from outbound_messages order by created_at desc limit ?").param(limit).query(MAPPER).list();
        }
        return jdbc.sql("select * from outbound_messages where business_id = ? order by created_at desc limit ?")
                .params(businessId, limit).query(MAPPER).list();
    }

    public List<Message> toRecipient(String recipient) {
        return jdbc.sql("select * from outbound_messages where recipient = ? order by created_at")
                .param(recipient).query(MAPPER).list();
    }

    /** Drops undelivered messages to an address (used for fictional demo accounts). */
    public int discardQueued(String recipient) {
        return jdbc.sql("delete from outbound_messages where recipient = ? and status = 'QUEUED'").param(recipient).update();
    }

    private static String truncate(String s, int max) {
        return s == null ? null : (s.length() > max ? s.substring(0, max - 1) + "…" : s);
    }
}
