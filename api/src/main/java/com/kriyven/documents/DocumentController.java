package com.kriyven.documents;

import com.kriyven.business.TenantAccess;
import com.kriyven.documents.DocumentService.DocumentContent;
import com.kriyven.documents.DocumentService.DocumentMeta;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/businesses/{businessId}/documents")
public class DocumentController {

    private final TenantAccess access;
    private final DocumentService documents;

    public DocumentController(TenantAccess access, DocumentService documents) {
        this.access = access;
        this.documents = documents;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public DocumentMeta upload(@PathVariable UUID businessId, @RequestPart("file") MultipartFile file,
                               @RequestParam(required = false) String kind) throws IOException {
        var ctx = access.require(businessId);
        return documents.store(ctx, kind, file.getOriginalFilename(), file.getBytes());
    }

    @GetMapping
    public List<DocumentMeta> list(@PathVariable UUID businessId, @RequestParam(required = false) String kind) {
        return documents.list(access.require(businessId), kind);
    }

    @GetMapping("/{id}/content")
    public ResponseEntity<byte[]> content(@PathVariable UUID businessId, @PathVariable UUID id) {
        DocumentContent doc = documents.get(access.require(businessId), id);
        boolean inline = doc.meta().contentType().startsWith("image/") && !doc.meta().contentType().equals("image/heic");
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(doc.meta().contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                        .filename(doc.meta().fileName()).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; img-src 'self'; sandbox")
                .cacheControl(CacheControl.noStore())
                .body(doc.content());
    }
}
