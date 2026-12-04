# Kriyven REST API (v1 contract)

Base path: `/api`. JSON everywhere (camelCase). Interactive docs: `/swagger-ui.html`,
machine-readable: `/v3/api-docs`.

* **Auth**: `Authorization: Bearer <jwt>` (from register/login). The token only identifies
  the user. Business access is always derived server-side from the user's membership.
* **Tenancy**: business-scoped endpoints live under `/api/businesses/{businessId}/...`.
  A user who is not a member receives `404` (existence is not leaked).
* **Money / quantities**: JSON numbers, parsed as exact decimals. Currency INR, dates in
  `Asia/Kolkata`, date fields `YYYY-MM-DD`, timestamps ISO-8601 UTC.
* **Idempotency**: `POST .../records`, `.../stock/movements`, `.../money/entries` and `.../invoices` accept an
  `Idempotency-Key` header; a retry with the same key returns the original result. The PWA's offline queue relies
  on this to replay writes safely.

## Errors

All errors use RFC 7807 problem details:

```json
{ "type": "about:blank", "title": "Unprocessable Entity", "status": 422,
  "detail": "Configuration is invalid", "code": "CONFIG_INVALID",
  "errors": [ { "path": "entities[0].fields[2].target", "message": "Unknown entity 'pet'" } ] }
```

Common codes: `VALIDATION_FAILED` (422), `CONFIG_INVALID` (422), `NOT_FOUND` (404),
`FORBIDDEN` (403), `UNAUTHENTICATED` (401), `CONFLICT` (409, e.g. stale `version`),
`TRANSITION_NOT_ALLOWED` (422), `INSUFFICIENT_STOCK` (422), `RATE_LIMITED` (429),
`MODULE_DISABLED` (422), `PLAN_LIMIT_REACHED` (402), `DUPLICATE_INVOICE` (409), `TOKEN_INVALID` (422),
`UNSUPPORTED_FILE` (422), `PAYMENTS_NOT_CONNECTED` (422), `PAYMENT_PROVIDER_ERROR` (502), `AI_UNAVAILABLE` /
`TRANSCRIPTION_UNAVAILABLE` (503).

## Auth (public)

| Method | Path | Body → Response |
|---|---|---|
| POST | `/auth/register` | `{email, password(≥8), displayName, businessName, templateKey?, config?, referralCode?}` → `201 {token, user, business}` |
| POST | `/auth/login` | `{email, password}` → `{token, user}` |
| GET | `/auth/me` | → `{user:{id,email,displayName,emailVerified,phone,platformAdmin}, memberships:[…]}` |
| PATCH | `/auth/me` | `{displayName?, phone?}` → same as GET (phone is normalised to `+91…`) |
| POST | `/auth/password-reset/request` | `{email}` → `202` (same answer whether or not the account exists) |
| POST | `/auth/password-reset/confirm` | `{token, password}` → `204`; signs out every existing session; marks the email verified |
| POST | `/auth/verify-email/request` | (logged in) → `202` |
| POST | `/auth/verify-email/confirm` | `{token}` → `204` |

Reset links are valid for 1 hour, verification links for 48 hours; both are single-use and stored only as hashes.

`register` creates the user, the business, an `OWNER` membership, a Free subscription and configuration
version 1 (ACTIVE) from `templateKey` (default `other`). If `config` (a full configuration
object, e.g. accepted from an AI onboarding suggestion previewed by the user) is supplied it
is validated and used instead of the template.

## Templates (public)

| Method | Path | Response |
|---|---|---|
| GET | `/templates` | `[{key, name, description, industry, entityLabels:[...]}]` (includes `other`) |
| GET | `/templates/{key}` | `{key, name, description, industry, config}` |

## Businesses

| Method | Path | Body → Response |
|---|---|---|
| GET | `/businesses` | → `[{id, name, businessType, role}]` |
| POST | `/businesses` | `{name, templateKey?}` → `201 Business` (caller becomes OWNER) |
| GET | `/businesses/{bid}/workspace` | → Workspace (below) |
| GET | `/businesses/{bid}/members` | OWNER → `[{userId, email, displayName, role}]` |
| POST | `/businesses/{bid}/members` | OWNER, `{email, displayName, password, role}` → `201 Member` (creates the user if needed) |
| GET | `/businesses/{bid}/referrals` | → `{referralCode, referredCount, referred:[{businessName, createdAt}]}` |
| GET | `/businesses/{bid}/audit` | OWNER → `[AuditEvent]` (latest 200) |

Workspace:

```json
{
  "business": {"id": "…", "name": "Paws & Suds", "businessType": "other", "currency": "INR",
               "timezone": "Asia/Kolkata", "referralCode": "K7Q2XP"},
  "role": "OWNER",
  "configVersion": 2,
  "config": { "…full configuration, restricted fields removed if not permitted…" },
  "permissions": {
    "entities": { "appointment": ["read","create","update","delete","transition"] },
    "inventory": ["read","move","manage"],
    "canManageConfig": true,
    "canViewRestricted": true,
    "canManageMembers": true
  }
}
```

## Configuration

| Method | Path | Body → Response |
|---|---|---|
| GET | `/businesses/{bid}/config` | OWNER → `ConfigVersion` (active, with full unfiltered `config`) |
| GET | `/businesses/{bid}/config/versions` | → `[ConfigVersion]` (without `config`) |
| GET | `/businesses/{bid}/config/versions/{n}` | OWNER → `ConfigVersion` with `config` |
| POST | `/businesses/{bid}/config/proposals` | OWNER, `{config, summary}` → `201 Proposal` or 422 `CONFIG_INVALID` |
| GET | `/businesses/{bid}/config/proposals/{n}` | → `Proposal` |
| POST | `/businesses/{bid}/config/proposals/{n}/approve` | OWNER → `ConfigVersion` (now ACTIVE) |
| POST | `/businesses/{bid}/config/proposals/{n}/reject` | OWNER → `ConfigVersion` (REJECTED) |
| POST | `/businesses/{bid}/config/versions/{n}/restore` | OWNER → `201 Proposal` (copy of version n) |
| POST | `/businesses/{bid}/config/template-proposals` | OWNER, `{templateKey}` → `201 Proposal` |

```json
ConfigVersion = {"version": 2, "status": "PROPOSED|ACTIVE|SUPERSEDED|REJECTED",
  "source": "TEMPLATE|MANUAL|AI|RESTORE|ONBOARDING", "summary": "…", "baseVersion": 1,
  "createdBy": "user id", "createdAt": "…", "decidedBy": null, "decidedAt": null, "config": {…}}
Proposal = {"proposal": ConfigVersion, "diff": [{"path": "entities.appointment.fields.price",
  "change": "added|removed|changed", "before": …, "after": …}],
  "warnings": ["Field 'notes' removed: existing values are kept but hidden"]}
```

Approving a proposal whose `baseVersion` is no longer the active version fails with 409
`CONFLICT` (re-propose against the latest version).

## Records (custom entities)

| Method | Path | Body → Response |
|---|---|---|
| GET | `/businesses/{bid}/entities/{entity}/records` | query: `stage`, `q`, `sort` (e.g. `-createdAt`, `price`), `page` (0-based), `size` (≤ 200), `f.<field>=<value>` (equality) → `{items:[Record], total, page, size}` |
| POST | `/businesses/{bid}/entities/{entity}/records` | `{data:{…}}` (+ optional `Idempotency-Key`) → `201 Record` |
| GET | `/businesses/{bid}/entities/{entity}/records/{id}` | → `Record` |
| PATCH | `/businesses/{bid}/entities/{entity}/records/{id}` | `{data:{partial}, version}` → `Record` (409 if version stale) |
| DELETE | `/businesses/{bid}/entities/{entity}/records/{id}` | → `204` (soft delete) |
| GET | `/businesses/{bid}/entities/{entity}/records/{id}/transitions` | → `[{to, label, requiresApproval, allowed, reviewMaterials, paymentRequired, missingFields:[…]}]` |
| POST | `/businesses/{bid}/entities/{entity}/records/{id}/transitions` | `{to, comment?, materials?:{itemId:quantity}}` → `200 {record, approval:null}` or `202 {record, approval}` |
| GET | `/businesses/{bid}/entities/{entity}/records/{id}/history` | → `[AuditEvent]` |
| GET | `/businesses/{bid}/entities/{entity}/records/{id}/related` | → `[{entity, via, records:[Record]}]` |

Record responses include the visible payment mapping and a role-specific `canRecordPayment` flag. When a transition sets `reviewMaterials`, submit item quantities in their stocking units or send an empty object to confirm zero usage. For a transition that requires approval, stock is issued when the approver confirms it. A transition with `paymentRequired` becomes available for settlement when the balance is covered.

```json
Record = {"id": "…", "entity": "appointment", "title": "Bruno", "stage": "booked",
  "data": {"petName": "Bruno", "price": 799.00, "margin": 549.00},
  "pendingApproval": {"id": "…", "toStage": "done"} | null,
  "version": 3, "createdAt": "…", "updatedAt": "…", "createdBy": "…"}
```

Computed and rollup values are included in `data` (read-only; ignored on write).
Restricted fields are omitted for users without `viewRestricted`, and rejected on write.

## Approvals and notifications

| Method | Path | Body → Response |
|---|---|---|
| GET | `/businesses/{bid}/approvals?status=PENDING` | → `[Approval]` |
| POST | `/businesses/{bid}/approvals/{id}/approve` | `{comment?}` → `Approval` (transition applied) |
| POST | `/businesses/{bid}/approvals/{id}/reject` | `{comment?}` → `Approval` |
| GET | `/businesses/{bid}/notifications?unreadOnly=true` | → `[{id, message, recordId, entity, createdAt, read}]` |
| POST | `/businesses/{bid}/notifications/{id}/read` | → `204` |

```json
Approval = {"id": "…", "recordId": "…", "entity": "appointment", "recordTitle": "Bruno",
  "fromStage": "booked", "toStage": "done", "status": "PENDING|APPROVED|REJECTED",
  "requestedBy": "…", "requestedAt": "…", "decidedBy": null, "decidedAt": null, "comment": null}
```

## Dashboards and reports

| Method | Path | Response |
|---|---|---|
| GET | `/businesses/{bid}/dashboards/{key}` | `{key, label, widgets:[Widget]}` |
| GET | `/businesses/{bid}/reports/{key}` | `{key, label, columns:[{key,label,type}], rows:[{…}], groups:[{key,label,count,aggregates:{…}}], totals:{…}}` |

```json
Widget = {"key": "revenue", "type": "sum", "label": "Revenue",
  "value": 1598.00,                      // count/sum/avg
  "groups": [{"key": "booked", "label": "Booked", "value": 2}],   // groupCount/groupSum
  "records": [Record],                   // recent
  "items": [Item]}                       // lowStock
```

## Inventory

| Method | Path | Body → Response |
|---|---|---|
| GET | `/businesses/{bid}/items?q=&category=&lowOnly=&barcode=` | → `[Item]` (`barcode` = exact lookup) |
| POST | `/businesses/{bid}/items` | `{sku, name, unit, category?, lowStockThreshold?, barcode?, data?}` → `201 Item` |
| GET | `/businesses/{bid}/items/{id}` | → `Item` |
| PATCH | `/businesses/{bid}/items/{id}` | partial `{name?, category?, lowStockThreshold?, barcode? ("" clears), data?}` → `Item` |
| POST | `/businesses/{bid}/stock/movements` | `{itemId, type: RECEIPT|ISSUE|ADJUSTMENT|COUNT, quantity, reason?, recordId?, expectedBalance?}` (+ `Idempotency-Key`) → `201 {movement, balance}` |
| GET | `/businesses/{bid}/stock/movements?itemId=` | → `[Movement]` (latest first, ≤ 200) |

```json
Item = {"id": "…", "sku": "SHAMPOO-1L", "name": "Oatmeal shampoo", "unit": "l",
  "category": "grooming", "lowStockThreshold": 2, "balance": 5.5, "lowStock": false, "data": {}}
Movement = {"id": "…", "itemId": "…", "type": "RECEIPT", "quantity": 10, "reason": "…",
  "recordId": null, "createdBy": "…", "createdAt": "…"}
```

`quantity` is positive for RECEIPT/ISSUE; ADJUSTMENT may be negative. COUNT takes the absolute quantity physically remaining (including zero) and records the signed change under an item lock. For a count, supplying the last observed `expectedBalance` rejects a stale count with HTTP 409. All API quantities use the item's stock unit. The configured precision applies, with at least six decimal places for kg and three for g and ream. ISSUE beyond balance → 422 `INSUFFICIENT_STOCK` unless
`inventory.allowNegativeStock`.

## AI (assistive, never the source of truth)

| Method | Path | Body → Response |
|---|---|---|
| POST | `/ai/onboarding/suggest` (public, rate-limited) | `{description, language?}` → `{templateKey, rationale, config, provider}` (validated, **not stored**) |
| POST | `/businesses/{bid}/ai/config-proposals` | OWNER, `{request}` → `201 Proposal` (source `AI`, still needs approval) |
| POST | `/ai/support` (public, rate-limited) | `{question, language?}` → `{answer, sources:[…], provider}` |

When the AI provider is unavailable the endpoints return `503 AI_UNAVAILABLE`; nothing else
in the application depends on AI.

| Method | Path | Body → Response |
|---|---|---|
| POST | `/businesses/{bid}/ai/assistant` | `{question, language?}` → `{answer, facts:[…], toolsUsed:[…], provider}` |
| POST | `/businesses/{bid}/ai/voice` | JSON `{text, language?}` or multipart `audio` (+`language`) → `VoiceDraft` |

The assistant can only call read-only tools (`get_dues`, `get_cash_summary`, `get_low_stock`, `get_item_stock`,
`count_records`, `search_records`, `get_pending_approvals`), each checked against the member's permissions.
`VoiceDraft` = `{transcript, type: stockMovement|moneyEntry|record|unknown, movementType, itemId, itemName, quantity,
unit, kind, amount, partyRecordId, partyName, category, mode, notes, entity, title, warnings:[…]}`; it is never saved
by the server — the app shows it and saves through the normal endpoints after the person confirms.

## Documents

| Method | Path | Body → Response |
|---|---|---|
| POST | `/businesses/{bid}/documents` | multipart `file` (+ `kind`: receipt\|invoice\|photo\|other) → `201 {id, kind, fileName, contentType, sizeBytes, sha256, duplicate, …}` |
| GET | `/businesses/{bid}/documents?kind=` | → `[DocumentMeta]` |
| GET | `/businesses/{bid}/documents/{id}/content` | → file bytes (`nosniff`, sandboxed CSP) |

≤ 5 MB; JPEG, PNG, WebP, HEIC, PDF or UTF-8 text, detected from the content (not the file name). Uploading the
same bytes again returns the existing document with `duplicate: true`.

## Purchases (bill / receipt → stock)

| Method | Path | Body → Response |
|---|---|---|
| POST | `/businesses/{bid}/purchases/drafts` | `{documentId?}` → `201 Draft` (AI reads the document; without one, an empty draft for manual entry) |
| GET | `/businesses/{bid}/purchases/drafts?status=DRAFT` | → `[Draft]` |
| POST | `/businesses/{bid}/purchases/drafts/{id}/discard` | → `Draft` |
| POST | `/businesses/{bid}/purchases/drafts/{id}/confirm` | `{supplierName, supplierGstin?, partyRecordId?, invoiceNumber?, invoiceDate?, total?, paidAmount?, paymentMode?, lines:[{itemId \| newItem:{sku,name,unit,category?}, description?, quantity, unitPrice?}]}` → `201 Receipt` |
| GET | `/businesses/{bid}/purchases` · `/purchases/{id}` | → `[Receipt]` · `Receipt` |

`Draft.lines[]` carry the suggested `itemId` with `match: sku|name|similar|none`; `warnings` flag totals that do not
add up, unit mismatches, an invalid GSTIN and bills/photos already recorded; `uncertain` lists fields the AI was
unsure about. Confirming is atomic and idempotent (a retry returns the same receipt): stock RECEIPT movements,
the purchase record and — when the money module is on — a supplier `BILL` (and `PAYMENT_OUT` for `paidAmount`).
The same supplier + bill number twice → `409 DUPLICATE_INVOICE`.

## Money (module `money`; permissions read / record / invoice)

| Method | Path | Body → Response |
|---|---|---|
| POST | `/businesses/{bid}/money/entries` | `{kind: INCOME\|EXPENSE\|PAYMENT_IN\|PAYMENT_OUT\|BILL, amount, date?, partyRecordId? \| partyName?, recordId?, invoiceId?, category?, mode?, reference?, notes?}` (+ `Idempotency-Key`) → `201 Entry` |
| GET | `/businesses/{bid}/money/entries?from=&to=&kind=&party=&recordId=&invoiceId=` | → `[Entry]` |
| POST | `/businesses/{bid}/money/entries/{id}/void` | `{reason}` → `Entry` |
| GET | `/businesses/{bid}/money/parties` | → `[{partyKey, partyRecordId, partyName, invoiced, received, billed, paid, receivable, payable}]` |
| GET | `/businesses/{bid}/money/summary?from=&to=` | → `{cashIn, cashOut, net, income, expenses, invoiced, billed, expensesByCategory, incomeByCategory, totalReceivable, totalPayable}` |

Payments and bills need a party (a record of a configured `money.partyEntities` entity, or a name). Categories must
be configured. `INVOICE` entries come only from invoices and are voided by cancelling the invoice.

## GST invoices

| Method | Path | Body → Response |
|---|---|---|
| GET / PUT | `/businesses/{bid}/profile` | `{legalName, gstin, address, stateCode, phone, email, upiId, invoicePrefix, invoiceTerms}` (PUT: OWNER) |
| POST | `/businesses/{bid}/invoices` | `{buyer:{partyRecordId? \| name, gstin?, address?, phone?, email?, stateCode?}, invoiceDate?, dueDate?, recordId?, notes?, deductStock?, lines:[{itemId?, description?, hsnSac?, quantity, unit?, unitPrice, discount?, gstRate?}]}` (+ `Idempotency-Key`) → `201 Invoice` |
| GET | `/businesses/{bid}/invoices?status=&q=` · `/invoices/{id}` | → `[InvoiceSummary]` · `Invoice` |
| POST | `/businesses/{bid}/invoices/{id}/cancel` | `{reason}` → `Invoice` (voids the receivable, returns deducted stock) |
| POST | `/businesses/{bid}/invoices/{id}/send` | `{channels:[email\|sms\|whatsapp], phone?, email?}` → `{queued, skipped}` |
| POST | `/businesses/{bid}/invoices/{id}/payment-link` | → `201 {url, provider}` |
| GET | `/public/invoices/{token}` | public, rate-limited → `Invoice` (buyer contact details removed) |

Numbers are `{prefix}/{FY}/{seq}` (e.g. `INV/2627/0001`, ≤ 16 characters, sequential per financial year).
Same state → CGST + SGST; otherwise IGST (place of supply = buyer GSTIN state, else `buyer.stateCode`, else seller
state). GST rates: 0, 0.1, 0.25, 1.5, 3, 5, 12, 18, 28, 40. Without a GSTIN the business issues a *Bill of Supply*
and cannot charge GST. Lines round to paise, the total to the rupee (`roundOff`). `amountInWords` uses lakh/crore.
E-invoicing (IRN/QR from the IRP) and e-way bills are not included. PDFs are produced by the browser's print dialog.

## Payments and subscription billing

| Method | Path | Body → Response |
|---|---|---|
| GET | `/businesses/{bid}/payments/status` | → `{provider: mock\|razorpay, connected, keyId, webhookUrl}` |
| PUT / DELETE | `/businesses/{bid}/payments/razorpay` | OWNER, `{keyId, keySecret, webhookSecret}` (stored encrypted) |
| POST | `/webhooks/razorpay/business/{bid}` | Razorpay → `X-Razorpay-Signature` (HMAC-SHA256 of the raw body) checked; `payment_link.paid` records a `PAYMENT_IN` |
| GET | `/public/plans` | → `[{key, name, priceInr, maxUsers, maxRecordsPerMonth}]` |
| GET | `/businesses/{bid}/billing` | → `{planKey, planName, status, pendingPlanKey, currentPeriodEnd, usage:{members, recordsThisMonth}, limits, plans, provider}` |
| POST | `/businesses/{bid}/billing/checkout` | OWNER, `{planKey}` → `{checkoutUrl, subscriptionId}` |
| POST | `/businesses/{bid}/billing/cancel` | OWNER → `BillingView` (plan stays until the paid period ends) |
| POST | `/webhooks/razorpay/platform` | Razorpay subscription events (`activated`, `charged`, `pending`, `halted`, `cancelled`, `completed`) |
| GET / POST | `/public/mock-payments/{linkId}` · `/pay`, `/businesses/{bid}/billing/mock-complete` | simulated checkout, only when `KRIYVEN_PAYMENTS_PROVIDER=mock` |

Webhooks are de-duplicated by `X-Razorpay-Event-Id`. Plan limits (Free: 10 users, 200 new records/month) return
`402 PLAN_LIMIT_REACHED`.

## Messages and platform analytics

| Method | Path | Body → Response |
|---|---|---|
| GET | `/businesses/{bid}/messages` | OWNER → recent email/SMS/WhatsApp deliveries `[{channel, recipient, status, attempts, lastError, …}]` (bodies omitted) |
| GET | `/platform/analytics` | verified `KRIYVEN_PLATFORM_ADMINS` only → users, DAU/WAU/MAU, sign-ups per week, activation, weekly retention cohorts, 30-day churn, plans and MRR, referrals |
