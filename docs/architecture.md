# Architecture

```
Browser / installed PWA (Android, iPhone, desktop)
        │  HTTPS, JSON, Bearer JWT
        ▼
Spring Boot modular monolith (one container; also serves the PWA)
  auth ─ business (tenancy, members, referrals) ─ config (schema, validator, versions, templates)
  records (generic entities, derived values) ─ workflow (transitions, approvals)
  automation (rules, notifications, messages) ─ analytics (dashboards, reports) ─ inventory (items, barcodes, ledger)
  documents ─ purchasing (bill scan → draft → confirm) ─ money (ledger, balances) ─ invoicing (GST)
  payments (Razorpay links, webhooks) ─ billing (plans, subscriptions) ─ messaging (outbox: SMTP, Twilio)
  account (reset, verification) ─ assistant + voice ─ platform (activity, retention analytics)
  ai (provider interface: mock | openai) ─ audit
        │                                   │
        ▼                                   ▼
   PostgreSQL (Flyway)       AI · SMTP · Twilio · Razorpay (all optional, server-side keys, simulated by default)
```

## The universal engine

Kriyven has **no industry code**. A business is described by a versioned JSON configuration
(see [configuration-schema.md](configuration-schema.md)):

| Need | Mechanism |
|---|---|
| Custom business entities & relationships | `entities[]` with typed `fields[]`, `reference` fields, `rollup` fields |
| Dynamic forms & custom fields | Field types + validation rules; the PWA renders forms from them |
| Workflows & approvals | `workflows[]` stages + transitions with roles, required fields, approval |
| Automation & notifications | `automations[]`: trigger → conditions → `notify` (in-app + email/SMS/WhatsApp) / `sendMessage` / `setField` |
| Dashboards & reports | `dashboards[]` widgets, `reports[]` with filters, grouping and aggregates |
| Inventory units & categories | `units[]` (with precision), `categories[]`, `inventory.itemFields` |
| Money | `money.partyEntities` (who can be a customer/supplier), expense and income categories |
| Terminology | `terminology` overrides ("Customers" → "Pet parents") |
| Roles & data visibility | `roles[]` permissions; `restricted` fields for financial data |
| Industry templates / "Other business" | JSON files in `api/src/main/resources/templates/` |
| AI onboarding & customization | AI → proposal → validation → diff preview → owner approval → new version |

Adding an industry = adding a template JSON file. Supporting a business with no template = configuration
(by the owner or the AI assistant). The acceptance test
[`UnsupportedBusinessTypeTest`](../api/src/test/java/com/kriyven/UnsupportedBusinessTypeTest.java) proves this
for a pet grooming salon and a tiffin service using only the public API.

## Safety properties

* **Tenant isolation:** membership resolved per request; every query filters by `business_id`; non-members get 404.
* **Allowlisted configuration:** unknown JSON properties rejected; field/trigger/action/widget types allowlisted;
  formulas are a tiny arithmetic grammar; message templates only substitute field values.
* **AI never acts:** it proposes; the owner approves; output is validated like any other input.
* **Money:** `BigDecimal` end-to-end, money fields limited to 2 decimals, quantities to the unit's precision.
  The ledger is append-only; balances are derived, corrections are voids.
* **Retries:** `Idempotency-Key` on record creation, stock movements, money entries and invoices; optimistic
  locking on edits; webhook events de-duplicated; confirming a scanned bill is idempotent.
* **Audit:** every mutation is recorded with actor, target and (non-sensitive) details.
* **Secrets:** payment keys encrypted at rest (AES-GCM); reset/verification tokens and public invoice tokens stored
  only as SHA-256 hashes; a password reset revokes existing sessions (token version in the JWT).
* **Uploads:** type detected from content, 5 MB cap, served with `nosniff` and a sandboxing CSP.

## Known limits (pilot)

* Records of one entity are loaded in memory for filtering, sorting and rollups — fine for pilot scale.
* Rate limiting and the outbox dispatcher are single-instance (use row locking before running several instances).
* Documents are stored in the database (simple backups); move to object storage when volumes grow.
* Live providers (OpenAI vision/transcription/function calling, SMTP, Twilio, Razorpay) are contract-tested
  against mocked HTTP servers only; see [roadmap.md](roadmap.md).
