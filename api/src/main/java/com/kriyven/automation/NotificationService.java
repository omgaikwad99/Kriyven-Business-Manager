package com.kriyven.automation;

import com.kriyven.business.AccessContext;
import com.kriyven.business.MembershipRepository;
import com.kriyven.messaging.OutboxService;
import com.kriyven.messaging.OutboxService.Channel;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.Db;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class NotificationService {

    public record NotificationView(UUID id, String message, UUID recordId, String entity, Instant createdAt,
                                   boolean read) {
    }

    private final JdbcClient jdbc;
    private final MembershipRepository memberships;
    private final OutboxService outbox;
    private final Clock clock;

    public NotificationService(JdbcClient jdbc, MembershipRepository memberships, OutboxService outbox, Clock clock) {
        this.jdbc = jdbc;
        this.memberships = memberships;
        this.outbox = outbox;
        this.clock = clock;
    }

    public int notifyRoles(UUID businessId, Collection<String> roles, String message, UUID recordId, String entityKey) {
        return notifyRoles(businessId, roles, message, recordId, entityKey, List.of());
    }

    /** In-app notification always; additionally email/SMS/WhatsApp to members who have that contact detail. */
    public int notifyRoles(UUID businessId, Collection<String> roles, String message, UUID recordId, String entityKey,
                           Collection<String> channels) {
        Set<UUID> recipients = new LinkedHashSet<>(memberships.userIdsWithRoles(businessId, roles));
        recipients.forEach(user -> notifyUser(businessId, user, message, recordId, entityKey));
        if (!channels.isEmpty() && !roles.isEmpty()) {
            jdbc.sql("""
                            select u.email, u.phone from memberships m join users u on u.id = m.user_id
                            where m.business_id = :b and m.role in (:roles)""")
                    .param("b", businessId).param("roles", List.copyOf(roles))
                    .query((rs, i) -> new String[]{rs.getString("email"), rs.getString("phone")})
                    .list()
                    .forEach(contact -> {
                        if (channels.contains("email")) {
                            outbox.enqueue(businessId, Channel.EMAIL, contact[0], "Kriyven notification", message);
                        }
                        if (channels.contains("sms")) {
                            outbox.enqueue(businessId, Channel.SMS, contact[1], null, message);
                        }
                        if (channels.contains("whatsapp")) {
                            outbox.enqueue(businessId, Channel.WHATSAPP, contact[1], null, message);
                        }
                    });
        }
        return recipients.size();
    }

    public void notifyUser(UUID businessId, UUID userId, String message, UUID recordId, String entityKey) {
        String text = message.length() > 500 ? message.substring(0, 497) + "..." : message;
        jdbc.sql("""
                        insert into notifications (id, business_id, user_id, message, record_id, entity_key, created_at)
                        values (?, ?, ?, ?, ?, ?, ?)""")
                .params(UUID.randomUUID(), businessId, userId, text, recordId, entityKey, Db.ts(clock.instant()))
                .update();
    }

    public List<NotificationView> list(AccessContext ctx, boolean unreadOnly) {
        String sql = "select * from notifications where business_id = ? and user_id = ?"
                + (unreadOnly ? " and read_at is null" : "") + " order by created_at desc, id limit 200";
        return jdbc.sql(sql).params(ctx.businessId(), ctx.userId())
                .query((rs, i) -> new NotificationView(Db.uuid(rs, "id"), rs.getString("message"),
                        Db.uuid(rs, "record_id"), rs.getString("entity_key"), Db.instant(rs, "created_at"),
                        rs.getObject("read_at") != null))
                .list();
    }

    public void markRead(AccessContext ctx, UUID id) {
        int updated = jdbc.sql("""
                        update notifications set read_at = coalesce(read_at, ?)
                        where business_id = ? and user_id = ? and id = ?""")
                .params(Db.ts(clock.instant()), ctx.businessId(), ctx.userId(), id).update();
        if (updated == 0) {
            throw ApiException.notFound("Notification");
        }
    }
}
