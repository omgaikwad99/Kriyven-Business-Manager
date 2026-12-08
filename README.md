# Kriyven

**An AI-assisted, self-service business management platform that configures itself to any business.**

Printing presses and construction companies are the first pilot customers, but nothing in the code is specific
to them. Every business — a print shop, a builder, a kirana store, a pet-grooming salon or a business type
nobody has thought of yet — is described by a versioned, validated JSON configuration: its records and fields,
relationships, workflow stages and approvals, automation rules, dashboards, reports, inventory units,
categories, roles and even its vocabulary.

The AI assistant turns a plain-language description into a *proposed* configuration. The server validates it
against an allowlist, the owner sees a diff, and only an explicit approval makes it live. The AI never
generates or runs code.

## What it does

| Area | Features |
|---|---|
| Any business, by configuration | Custom records, fields, relationships, workflows + approvals, automations, dashboards, reports, roles, units, categories, terminology; templates + "Other business"; AI-assisted setup and changes |
| Stock | Items with units/categories, append-only stock ledger, low-stock alerts, **barcode scanning**, **📷 bill / receipt photo → reviewed draft → stock** |
| Money | Income, expenses, payments in/out, supplier bills; **who owes whom** per customer/supplier; monthly summary |
| Invoices | **GST tax invoices / bills of supply** (CGST/SGST/IGST, HSN, amount in words), print / save as PDF, UPI QR, shareable link, **online payment links (Razorpay)**, send by WhatsApp/SMS/email |
| AI helpers | Onboarding + configuration assistant, customer support chat, **business assistant** ("what are my dues this month?"), **voice entry** ("Ramesh ko 500 diye") |
| Messages | Email, SMS and WhatsApp alerts from automations; message a customer from a record |
| Accounts | Email verification, password reset, team members with roles |
| Works anywhere | Installable PWA, English/हिन्दी/मराठी, **offline mode** (cached reads + queued writes that sync later) |
| SaaS | Landing page, interactive demo, self-service sign-up, referrals, multilingual tutorials, **plans and subscription billing**, **retention analytics** for the operator |

All external services (OpenAI, SMTP, Twilio, Razorpay) are **off by default** and replaced by free simulators,
so everything above runs locally with no accounts. See [docs/deployment.md](docs/deployment.md#switching-on-real-providers-all-off-by-default).

```
web/     React + TypeScript PWA (landing page, demo, onboarding, config-driven app, tutorials)
api/     Java 21 + Spring Boot modular monolith (REST, auth, tenancy, configuration engine, AI layer)
infra/   Docker Compose, env example, Render staging blueprint
docs/    Architecture, configuration schema, API contract, decision log, deployment, roadmap
```

## Quick start

**Fastest (JDK 21 only, local database file in `api/.data/`, fictional demo data):**

```powershell
cd api
.\gradlew.bat bootRun --args=--spring.profiles.active=local
```

API on http://localhost:8080 · Swagger UI http://localhost:8080/swagger-ui.html · health `/actuator/health`.
Demo logins (password `demo-pass-123`): `owner@printing.demo`, `staff@printing.demo`, `owner@builder.demo`,
`supervisor@builder.demo`.

To bring up component using docker:
docker compose -f infra/docker-compose.yml --env-file infra/.env up -d --build app

**PWA (Node 22):**

```powershell
cd web
npm install
npm run dev        # http://localhost:5173, proxies /api to :8080
```

**Full stack with PostgreSQL (Docker):**

```powershell
copy infra\.env.example infra\.env   # set KRIYVEN_JWT_SECRET to 32+ random characters
docker compose -f infra/docker-compose.yml --env-file infra/.env up --build
# open http://localhost:8080
```

## Tests

```powershell
cd api;  .\gradlew.bat test        # JUnit + MockMvc (H2 in PostgreSQL mode); PostgreSQL via Testcontainers when Docker runs
cd web;  npm test                   # Vitest (incl. a never-seen "beekeeping cooperative" rendered purely from config)
cd web;  npm run test:e2e           # Playwright on a Pixel 7 viewport (needs `npx playwright install chromium`)
# Full stack, real API: start the API (local profile), then  $env:KRIYVEN_LIVE='1'; npx playwright test
#   (e2e/live-api.spec.ts: sign-up + AI setup; e2e/live-business.spec.ts: invoice → payment, bill photo → stock,
#    assistant, voice entry, offline entry → sync)
```

Key backend suites:

| Test | Proves |
|---|---|
| `UnsupportedBusinessTypeTest` | A business type with **no template and no code** (pet grooming salon; tiffin service via AI onboarding) is configured and operated end to end through the public API: entities, references, validation, computed/rollup fields, custom roles, restricted fields, workflow + approval, automations, dashboard, report, inventory, tenant isolation, safe config evolution |
| `features.MoneyAndInvoiceTest` | GST maths and numbering, stock deduction and return on cancel, receivables, public link, mock online payment, sending by SMS, ledger voiding/idempotency/permissions; the same pet-grooming business gets invoicing **purely by configuration** and an owner can switch money on by asking the AI |
| `features.ReceiptToStockTest` | Bill → AI draft → confirm: item matching, warnings, idempotent confirm, duplicate bills refused, content-based upload checks, barcodes |
| `features.AccountAndMessagingTest` | Email verification, password reset revoking sessions, no account enumeration, automation messages on email/SMS/WhatsApp |
| `features.BillingAndPlatformTest` | Public plans, checkout activates only after confirmation, signed + de-duplicated webhooks, plan limits, retention analytics for verified admins only |
| `features.AssistantAndVoiceTest` | Assistant answers from the business's own data (English, Hinglish, Hindi, Marathi) within the member's permissions; voice sentences become drafts |
| `PilotTemplatesTest` | Pilot definition of done: printing job quotation → delivery with payments and costs; construction budget vs actual; stock increases once on retry; staff can't see financials |
| `SecurityAndTenancyTest` | 401/403/404 rules, cross-tenant access denied, owner-only capabilities, referrals, public AI endpoints |
| `ConfigValidatorTest`, `FormulaTest` | Allowlist validation, formula sandbox, restricted-data leak prevention, keyed diffs |
| `ArchitectureGuardTest` | Java source contains no industry vocabulary — industry knowledge lives only in JSON |
| `PostgresIntegrationTest` | Flyway + core flows on real PostgreSQL (skipped without Docker; runs in CI) |

## Configuration in one minute

```jsonc
{
  "schemaVersion": 1,
  "businessType": "petGrooming",
  "terminology": { "customers": "Pet parents" },
  "units": [{ "code": "bottle", "label": "Bottle", "decimals": 0 }],
  "entities": [{
    "key": "appointment", "label": "Appointment", "pluralLabel": "Appointments",
    "titleField": "summary", "workflow": "visitFlow",
    "fields": [
      { "key": "summary", "label": "Summary", "type": "text", "required": true },
      { "key": "price", "label": "Price", "type": "money" },
      { "key": "productCost", "label": "Product cost", "type": "money", "restricted": true },
      { "key": "margin", "label": "Margin", "type": "computed", "formula": "price - productCost", "restricted": true }
    ]
  }],
  "workflows": [{ "key": "visitFlow", "label": "Visit", "initialStage": "booked",
    "stages": [{ "key": "booked", "label": "Booked" }, { "key": "done", "label": "Done" }],
    "transitions": [{ "from": "booked", "to": "done", "approval": { "approverRoles": ["OWNER"] } }] }]
}
```

Full reference: [docs/configuration-schema.md](docs/configuration-schema.md). Templates live in
[api/src/main/resources/templates](api/src/main/resources/templates) — adding an industry is adding a JSON file.

## Documentation

* [Architecture](docs/architecture.md) — modules, universal engine, safety properties, known limits
* [API contract](docs/api.md) — endpoints, payloads, error codes (live OpenAPI at `/v3/api-docs`)
* [Configuration schema](docs/configuration-schema.md)
* [Decision log](docs/decision-log.md)
* [Running and deploying](docs/deployment.md) — local, staging on Render, backups/restore drill, monitoring
* [Roadmap and status](docs/roadmap.md)

## Ground rules

* Fictional data only in seeds and tests. No secrets in the repository (`infra/.env` is git-ignored).
* AI keys stay server-side; billable AI is off unless explicitly enabled by the owner
  (`KRIYVEN_AI_PROVIDER=openai` + `KRIYVEN_OPENAI_API_KEY`, optional `KRIYVEN_OPENAI_MODEL`).
* Email, SMS/WhatsApp, payments and subscriptions are simulated unless their provider variables are set
  (full list in [infra/.env.example](infra/.env.example)). Set `KRIYVEN_ENCRYPTION_KEY` and `KRIYVEN_PUBLIC_URL`
  before real use.
* Nothing is deployed automatically; staging/production need an explicit, manual step.
