package com.kriyven.documents;

import com.kriyven.audit.AuditService;
import com.kriyven.business.AccessContext;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.Db;
import com.kriyven.shared.Secrets;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Uploaded files (receipt photos, supplier invoices, any business paperwork). Stored in the database for the pilot;
 * the file type is decided from the content's magic bytes, never from the client-supplied name or header.
 */
@Service
public class DocumentService {

    public static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final Set<String> KINDS = Set.of("receipt", "invoice", "photo", "other");

    public record DocumentMeta(UUID id, String kind, String fileName, String contentType, int sizeBytes, String sha256,
                               UUID createdBy, Instant createdAt, boolean duplicate) {
    }

    public record DocumentContent(DocumentMeta meta, byte[] content) {
    }

    private static final RowMapper<DocumentMeta> META = (rs, i) -> new DocumentMeta(Db.uuid(rs, "id"), rs.getString("kind"),
            rs.getString("file_name"), rs.getString("content_type"), rs.getInt("size_bytes"), rs.getString("sha256"),
            Db.uuid(rs, "created_by"), Db.instant(rs, "created_at"), false);

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final Clock clock;

    public DocumentService(JdbcClient jdbc, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    /** Stores a file. Uploading identical bytes again returns the existing document (flagged duplicate). */
    @Transactional
    public DocumentMeta store(AccessContext ctx, String kind, String fileName, byte[] content) {
        String k = kind == null || kind.isBlank() ? "other" : kind.trim().toLowerCase();
        if (!KINDS.contains(k)) {
            throw ApiException.validation("kind", "must be one of " + KINDS);
        }
        if (content == null || content.length == 0) {
            throw ApiException.validation("file", "is empty");
        }
        if (content.length > MAX_BYTES) {
            throw ApiException.validation("file", "must be at most 5 MB");
        }
        String type = sniff(content);
        if (type == null) {
            throw ApiException.unprocessable("UNSUPPORTED_FILE", "Upload a JPEG, PNG, WebP or HEIC photo, a PDF, or a text file");
        }
        String sha = Secrets.sha256Hex(content);
        Optional<DocumentMeta> existing = jdbc.sql("""
                        select id, kind, file_name, content_type, size_bytes, sha256, created_by, created_at from documents
                        where business_id = ? and sha256 = ? order by created_at limit 1""")
                .params(ctx.businessId(), sha).query(META).optional();
        if (existing.isPresent()) {
            DocumentMeta d = existing.get();
            return new DocumentMeta(d.id(), d.kind(), d.fileName(), d.contentType(), d.sizeBytes(), d.sha256(),
                    d.createdBy(), d.createdAt(), true);
        }
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        String name = safeName(fileName, type);
        jdbc.sql("""
                        insert into documents (id, business_id, kind, file_name, content_type, size_bytes, sha256, content,
                                               created_by, created_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(id, ctx.businessId(), k, name, type, content.length, sha, content, ctx.userId(), Db.ts(now))
                .update();
        audit.record(ctx.businessId(), ctx.userId(), "DOCUMENT_UPLOADED", "document", id.toString(),
                Map.of("kind", k, "contentType", type, "sizeBytes", content.length));
        return new DocumentMeta(id, k, name, type, content.length, sha, ctx.userId(), now, false);
    }

    public List<DocumentMeta> list(AccessContext ctx, String kind) {
        if (kind != null && !kind.isBlank()) {
            return jdbc.sql("""
                            select id, kind, file_name, content_type, size_bytes, sha256, created_by, created_at from documents
                            where business_id = ? and kind = ? order by created_at desc limit 200""")
                    .params(ctx.businessId(), kind).query(META).list();
        }
        return jdbc.sql("""
                        select id, kind, file_name, content_type, size_bytes, sha256, created_by, created_at from documents
                        where business_id = ? order by created_at desc limit 200""")
                .param(ctx.businessId()).query(META).list();
    }

    public DocumentContent get(AccessContext ctx, UUID id) {
        return find(ctx.businessId(), id).orElseThrow(() -> ApiException.notFound("Document"));
    }

    public Optional<DocumentContent> find(UUID businessId, UUID id) {
        return jdbc.sql("select * from documents where business_id = ? and id = ?")
                .params(businessId, id)
                .query((rs, i) -> new DocumentContent(META.mapRow(rs, i), rs.getBytes("content")))
                .optional();
    }

    /** Detects the real file type from magic bytes. Returns null for anything not allowed. */
    static String sniff(byte[] b) {
        if (starts(b, 0xFF, 0xD8, 0xFF)) {
            return "image/jpeg";
        }
        if (starts(b, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) {
            return "image/png";
        }
        if (b.length >= 12 && starts(b, 'R', 'I', 'F', 'F') && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "image/webp";
        }
        if (starts(b, '%', 'P', 'D', 'F', '-')) {
            return "application/pdf";
        }
        if (b.length >= 12 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') {
            String brand = new String(b, 8, 4, StandardCharsets.US_ASCII);
            if (Set.of("heic", "heix", "hevc", "mif1", "msf1").contains(brand)) {
                return "image/heic";
            }
        }
        return looksLikeText(b) ? "text/plain" : null;
    }

    private static boolean looksLikeText(byte[] b) {
        int limit = Math.min(b.length, 4096);
        for (int i = 0; i < limit; i++) {
            int c = b[i] & 0xFF;
            if (c < 0x09 || (c > 0x0D && c < 0x20 && c != 0x1B)) {
                return false;
            }
        }
        try {
            StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b));
            return true;
        } catch (java.nio.charset.CharacterCodingException e) {
            return false;
        }
    }

    private static boolean starts(byte[] b, int... prefix) {
        if (b.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((b[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static String safeName(String fileName, String type) {
        String base = fileName == null ? "" : fileName.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (base.isEmpty()) {
            base = "upload";
        }
        if (base.length() > 120) {
            base = base.substring(base.length() - 120);
        }
        return base;
    }
}
