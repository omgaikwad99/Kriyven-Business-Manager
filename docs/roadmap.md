# Roadmap and status

Status legend: ✅ done in this iteration · 🟡 partial · ⏳ not started.

## Engineering milestones (from the build brief)

| Milestone | Status | Notes |
|---|---|---|
| 1. Foundation | ✅ | Monorepo (`web/`, `api/`, `infra/`, `docs/`), Flyway, JWT auth, owner/custom roles, tenant isolation, Docker Compose, env example, README |
| Universal configuration engine | ✅ | Schema, allowlist validator, versions, proposals, diff preview, approve/reject/restore, data-compatibility guard |
| 2. Shared modules | ✅ | Inventory (items, units, categories, barcodes, ledger, low stock); money ledger (income, expenses, payments in/out, supplier bills, invoices) with derived customer/supplier balances; document storage |
| 3. Custom templates | ✅ | Printing, construction, retail, other (all with the money module); dynamic fields, stage transitions, job costing, budget vs actual |
| 4. AI features | ✅ | Provider interface + deterministic mock; onboarding suggestion, configuration assistant, support; **bill/receipt photo → draft → review → atomic confirm**; **business assistant** with read-only, permission-checked tools; **voice entry** (browser speech or OpenAI transcription → draft). OpenAI paths contract-tested with a mocked server, not exercised live |
| 5. Release readiness | 🟡 | CI workflow, Dockerfile, staging blueprint, backup/restore guide ✅ (not executed). Offline mode ✅. Real-device PWA checks, k6 smoke tests, monitoring/alerting, pilot feedback checklist ⏳ |

## Business features (this iteration)

| Feature | Status | Notes |
|---|---|---|
| Receipt / invoice photo → stock | ✅ | Upload (camera on phones) → AI draft with item matching, unit/total/GSTIN/duplicate warnings → confirm (stock + purchase + supplier bill + optional payment), idempotent, duplicates refused |
| Document and photo storage | ✅ | Database-stored, ≤ 5 MB, content-type sniffing, duplicate detection |
| Voice entry | ✅ | Browser speech recognition (en-IN / hi-IN / mr-IN) or OpenAI transcription; English/Hindi grammar in the mock |
| Business assistant | ✅ | Dues, cash summary, low stock, item stock, counts, search, pending approvals |
| Retention analytics | ✅ | `/platform` for verified admins: DAU/WAU/MAU, sign-ups, activation, weekly cohorts, churn, plans/MRR, referrals |
| Money module | ✅ | Ledger + balances + summary + voiding; parties are any configured entity |
| GST invoices (print/PDF) + online payments | ✅ | Tax invoice / bill of supply, CGST/SGST/IGST, UPI QR, shareable link, Razorpay payment links (mock by default). No e-invoicing/e-way bill |
| Password reset + email verification | ✅ | Single-use hashed tokens; reset revokes sessions |
| Email / SMS / WhatsApp notifications | ✅ | Outbox with retries; SMTP + Twilio adapters (log by default); automation `channels` + `sendMessage`; send invoice |
| Offline mode | ✅ | Cached reads + IndexedDB replay queue for idempotent writes; sync status + review of rejected writes |
| Barcode scanning | ✅ | Native BarcodeDetector or ZXing fallback; unique barcode per item |
| Subscription billing | ✅ | Free / Growth ₹499 / Pro ₹1499; Razorpay Subscriptions + webhooks (mock checkout by default); limits enforced |

## Self-service SaaS capabilities

| Capability | Status | Notes |
|---|---|---|
| Public landing page | ✅ | Product pitch, how it works, templates from the API, "Other business", live pricing from the plans API, FAQ, support chat |
| Interactive demo | ✅ | `/demo`: a fictional business type with no template, run by an in-browser engine through the real UI |
| Self-service onboarding | ✅ | Sign-up → template or "Other business" → AI suggestion → preview → register (verified end to end against the live API) |
| Referral tracking | ✅ | Referral code per business, `?ref=` at sign-up, referral link + count in Settings |
| Multilingual tutorials | ✅ | Four tutorials fully in English / Hindi / Marathi; UI chrome partially translated (falls back to English) |
| AI customer support | 🟡 | Public chat widget; deterministic FAQ answers in 3 languages; LLM answers via the OpenAI provider once enabled |
| Retention analytics | ✅ | Daily activity per member and business; platform admin dashboard with cohorts, activation and churn |
| Billing / plans | ✅ | Self-service plan checkout and cancellation; simulated until Razorpay Subscriptions are configured |

## Next steps (proposed order)

1. Run the pilot flows on real devices with the two pilot owners; collect feedback (especially bill photos).
2. Turn on real providers one at a time on staging (SMTP → OpenAI → Razorpay test mode → Twilio) and run the
   live checks listed in [deployment.md](deployment.md).
3. Translate the new screens fully into Hindi and Marathi (currently key labels only; the rest falls back to English).
4. The demo sandbox: add money/invoice pages to the in-browser demo engine (they currently invite sign-up).
5. E-invoicing (IRN) for businesses above the threshold; GSTR-1 export.
6. PostgreSQL JSONB + indexes for large tenants; object storage for documents; Spring Boot 4 upgrade.
