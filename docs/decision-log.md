# Decision log

Newest first. Each entry: context → decision → consequences.

## D-020 Every external service has a simulated default (2026-11-30)
**Context:** Email, SMS/WhatsApp, payments, subscriptions and AI are paid, need accounts, and must not fire during
development or tests.
**Decision:** Each sits behind a small interface with a free default: `log` messaging, `mock` payments/billing
(simulated checkout pages), `mock` AI. Real providers (SMTP, Twilio, Razorpay, OpenAI) are switched on per
variable. Messages go through a database outbox (retries with backoff), never inline in a request.
**Consequences:** The whole product, including payments, can be demoed and tested offline. Live provider paths
are covered by contract tests against mocked HTTP servers but have not been exercised against real accounts.

## D-019 Businesses connect their own Razorpay; Kriyven never holds their money (2026-11-30)
**Decision:** Invoice payment links are created with each business's own Razorpay keys (encrypted with AES-GCM,
`KRIYVEN_ENCRYPTION_KEY`). Payments are recorded only from HMAC-verified, de-duplicated webhooks. Kriyven's own
Razorpay account is used only for its subscriptions.
**Consequences:** No payment-aggregator licensing for Kriyven; each business completes Razorpay KYC itself.

## D-018 Invoices are printed by the browser, not rendered server-side (2026-11-30)
**Context:** Hindi/Marathi names need correct Devanagari shaping, which Java PDF libraries handle poorly.
**Decision:** A print-optimised invoice page; "Print / Save as PDF" uses the browser. The same page is shared
publicly via an unguessable link (`/i/{token}`, token stored only as a hash).
**Consequences:** No PDF dependency; no server-generated PDF attachments in emails (a link is sent instead).

## D-017 GST invoicing without e-invoicing (2026-11-30)
**Decision:** Tax invoices / bills of supply with GSTIN checksum validation, CGST+SGST vs IGST by place of supply,
FY-wise numbering (≤ 16 chars), lakh/crore amount in words. IRN/e-invoice (IRP) and e-way bills are out of scope.
**Consequences:** Suitable for businesses below the e-invoicing turnover threshold; larger ones need an IRP
integration later.

## D-016 One money ledger, balances are derived (2026-11-30)
**Decision:** A single append-only ledger with kinds INCOME, EXPENSE, PAYMENT_IN, PAYMENT_OUT, BILL, INVOICE. Party
balances are computed (receivable = invoices − payments in; payable = bills − payments out). Corrections are voids.
Which entities are "parties" is configuration (`money.partyEntities`), so a pet-care business's "Pet parents" work
exactly like a shop's "Customers".
**Consequences:** No stored balances to drift. Existing template entities that model payments as records keep
working; businesses can move to the ledger at their own pace.

## D-015 AI drafts, people confirm (2026-11-30)
**Decision:** Receipt scanning and voice entry produce *drafts* only. Confirming a scanned bill is one atomic,
idempotent transaction (stock + purchase + bill); a supplier's bill number can be recorded once. The assistant
answers through read-only, permission-checked tools — it cannot change data.
**Consequences:** A misread photo can never silently change stock or money.

## D-014 Offline = cached reads + a replay queue for idempotent writes (2026-11-30)
**Decision:** The service worker caches API GETs (network-first). Creating records, stock movements, money entries
and uploads while offline are stored in IndexedDB and replayed in order with their idempotency keys; rejected
writes are parked for the person to review. Edits/transitions are not queued (they need fresh versions).
**Consequences:** No duplicate writes on replay; cached data and the queue are wiped on logout.

## D-013 Plans and limits (2026-11-30)
**Decision:** Free ₹0 (10 users, 200 new records/month), Growth ₹499/month (100 users, unlimited), Pro ₹1499/month
(500 users, unlimited), configured in `application.yml`. Limits are enforced server-side (`402 PLAN_LIMIT_REACHED`).
**Consequences:** Pricing changes are configuration; the landing page reads plans from the API.

## D-012 Industry vocabulary is banned from Java source (2026-11-30)
**Context:** "Avoid hardcoding industry-specific logic."
**Decision:** `ArchitectureGuardTest` fails the build if `src/main/java` mentions pilot-industry terms.
Templates (`resources/templates/*.json`) and demo scripts (`resources/demo/*.json`) carry all industry knowledge.
**Consequences:** New business types are data. Specialized needs must become generic capabilities
(new field type, widget type, action type) that every business can use.

## D-011 Deterministic mock AI is the default provider (2026-11-30)
**Context:** No billable AI without owner approval; tests must be reproducible; the app must work when AI is down.
**Decision:** `AiProvider` interface with `MockAiProvider` (keyword template matching, vocabulary adaptation for
unknown businesses, a small command grammar for changes, FAQ-based multilingual support) as default.
`OpenAiProvider` (Chat Completions, JSON mode) exists but only activates with `KRIYVEN_AI_PROVIDER=openai` +
`KRIYVEN_OPENAI_API_KEY` (model via `KRIYVEN_OPENAI_MODEL`, default `gpt-4.1-mini`). Its request/response handling
is unit-tested against a mocked HTTP server; it has not been run against the live service.
The brief named Gemini as the first adapter; the owner chose OpenAI instead (2026-11-30).
**Consequences:** The real LLM experience is not yet validated; the configuration-safety pipeline is.

## D-010 AI output is untrusted and goes through the human pipeline (2026-11-30)
**Decision:** Provider output is parsed by the strict allowlist codec and validator, then stored as a PROPOSED
version that an owner must approve. No code, SQL or scripts are ever generated or executed. Only setup text and
configuration JSON are sent to providers, never customer records.

## D-009 Derived values are computed at read time (2026-11-30)
**Context:** Job costing and budget-vs-actual need formulas and cross-record sums.
**Decision:** `computed` (safe arithmetic grammar) and `rollup` (sum/count over referencing records) fields are
calculated on read, never stored.
**Consequences:** No drift. Lists load all records of an entity per request; acceptable for pilot scale
(hundreds–low thousands of records per entity). Revisit with materialized rollups / JSONB indexes when needed.

## D-008 Configuration changes may not orphan data (2026-11-30)
**Decision:** Removing an entity with records, a stage in use, a role held by members, or a unit/category used by
items is rejected. Removing a field hides values but keeps them; restoring a version brings them back.
Proposals carry `baseVersion`; approving a stale proposal returns 409.

## D-007 Restricted fields instead of per-field ACLs (2026-11-30)
**Decision:** A field can be `restricted` (cost, margin, budgets). Only OWNER and roles with `viewRestricted`
see them in records, workspace config, dashboards, reports and automation messages. Validation forces derived
fields over restricted inputs to be restricted, and forbids notification templates that would leak them.

## D-006 Generic records in one table with JSON data (2026-11-30)
**Context:** Custom entities must work without schema migrations per tenant.
**Decision:** `records(business_id, entity_key, stage, data_json, row_version, ...)`. Typed, validated values per
field definition; optimistic locking via `row_version`; soft delete.
**Consequences:** Portable across H2 (tests) and PostgreSQL. `data_json` is VARCHAR for portability; a later
PostgreSQL-only migration can switch to JSONB with GIN indexes.

## D-005 Inventory is a typed module with configurable units, categories and item fields (2026-11-30)
**Decision:** Items + append-only stock movement ledger with a cached balance updated under a row lock.
Units carry decimal precision; idempotency keys make receipts safe to retry; negative stock blocked by default.

## D-004 Tenancy from membership, enforced per query (2026-11-30)
**Decision:** JWT carries only the user id. Every business-scoped request resolves membership server-side
(`TenantAccess`); non-members get 404. Every repository query filters by `business_id`.

## D-003 JdbcClient instead of JPA (2026-11-30)
**Decision:** Explicit SQL via Spring `JdbcClient` and Flyway migrations.
**Consequences:** Tenant filters are visible in every query; no lazy-loading surprises; slightly more mapping code.

## D-002 Spring Boot 3.5 (not 4.x) for the pilot (2026-11-30)
**Context:** Boot 4.2 is the newest; 3.5.16 is mature and well understood (Jackson 2, Security 6).
**Decision:** Start on 3.5.16; plan an upgrade to 4.x before general availability.

## D-001 Product name and scope (2026-11-30)
**Decision:** The product is **Kriyven** (the brief called it DukaanAI). It is industry-agnostic; printing and
construction are pilot templates only. This iteration delivers milestone 1 (foundation) plus the universal
configuration engine and the tests proving an unsupported business type works without code changes.
