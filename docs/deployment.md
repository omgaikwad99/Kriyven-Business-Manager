# Running and deploying Kriyven

Nothing has been deployed. These are the steps to do it once the owner approves.

## Local options

| Option | Needs | Command |
|---|---|---|
| API only, local file DB (`api/.data/`, survives restarts; delete the folder to start fresh) + demo data | JDK 21 | `cd api` → `gradlew bootRun --args=--spring.profiles.active=local` |
| PWA dev server against the API | Node 22 | `cd web` → `npm install` → `npm run dev` (proxies `/api` to `:8080`) |
| Full stack with PostgreSQL | Docker | `cp infra/.env.example infra/.env` (set `KRIYVEN_JWT_SECRET`) → `docker compose -f infra/docker-compose.yml --env-file infra/.env up --build` |

Demo logins (fictional, local/demo only): `owner@printing.demo`, `staff@printing.demo`,
`owner@builder.demo`, `supervisor@builder.demo` — password `demo-pass-123`.

## Trying the app on your phone (before hosting)

Phones only offer "Install app" — and only allow the camera (bill photos, barcodes) and microphone — on an
HTTPS address. `http://localhost` on the laptop doesn't count for the phone, and the dev server (`npm run dev`)
has no service worker. A free Cloudflare quick tunnel gives a temporary HTTPS address:

1. Start the API (`gradlew bootRun --args=--spring.profiles.active=local`).
2. In `web/`: `npm run build` then `npm run preview -- --port 4173` (serves the installable build, proxies `/api`).
3. Download `cloudflared` (https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-windows-amd64.exe)
   and run `cloudflared-windows-amd64.exe tunnel --url http://localhost:4173`. It prints a
   `https://<random>.trycloudflare.com` address.
4. Open that address on the phone. Android (Chrome): ⋮ menu → **Install app** / **Add to Home screen**.
   iPhone (Safari): Share → **Add to Home Screen**.
5. Optional: restart the API with `KRIYVEN_PUBLIC_URL=<that https address>` so links in emails open on the phone.

The laptop must stay on and the tunnel running; the address changes every time. Anyone with the address can reach
the app, so set `KRIYVEN_DEMO_SEED=false` (demo logins use a published password) and stop the tunnel when done.
Check your organisation's IT policy before running a tunnel on a managed laptop or network. For a permanent
address, host the app (see below).

## Environments

| Env | Database | Data | Secrets |
|---|---|---|---|
| DEV | H2 in-memory or local Postgres | Demo seed | Dev-only JWT secret |
| QA / staging | Separate managed Postgres | Demo seed (`KRIYVEN_DEMO_SEED=true`) | Own JWT secret |
| PROD / pilot | Separate paid Postgres with backups | Real data, `KRIYVEN_DEMO_SEED=false` | Own JWT secret, AI key only if approved |

## Staging on Render (proposed)

1. Push the repository to GitHub; confirm the `ci` workflow is green (API tests incl. PostgreSQL, web tests, image build).
2. Review `infra/render.staging.yaml` (plans/prices change). Copy it to `render.yaml` at the repo root, or create
   the service and database manually with the same settings.
3. In the Render dashboard set `KRIYVEN_JWT_SECRET` (`openssl rand -base64 48`). Keep `KRIYVEN_AI_PROVIDER=mock`
   until billable AI usage is approved.
4. Deploy manually (`autoDeploy: false`), then smoke test:
   `GET /actuator/health` → `UP`, `GET /api/templates`, sign up, create a record, open the dashboard.
5. Production: duplicate with a separate database and secrets, `KRIYVEN_DEMO_SEED=false`, explicit approval step.

## Backups and restore drill

* Use a paid database plan with automated daily backups before storing real customer data.
* Logical backup: `pg_dump --format=custom --no-owner -d "$DATABASE_URL" -f kriyven-$(date +%F).dump`
* Restore drill (monthly, into a scratch database — never over production):
  `createdb kriyven_restore_test` → `pg_restore --no-owner -d kriyven_restore_test kriyven-YYYY-MM-DD.dump` →
  start the app against it and check: login works, record counts match, latest audit events are present.
* Flyway runs on start-up; schema changes are forward-only migrations.

## Monitoring (minimum)

* Health: `/actuator/health` (liveness/readiness groups enabled) for the platform health check.
* Logs: application logs to stdout; request bodies, tokens and AI prompts are not logged.
  With `KRIYVEN_EMAIL_PROVIDER=log` / `KRIYVEN_PHONE_PROVIDER=log` message bodies (which contain links) are written
  to the log — fine for development, switch to real providers before inviting real users.
* Alerts (to set up): health check failures, 5xx rate, database storage > 80%, outbound messages stuck in
  `FAILED` (Settings → Messages sent shows per-business delivery status).

## Switching on real providers (all off by default)

Every external service has a free, simulated default so the whole product works locally and in tests.
Turn real ones on only when you are ready; each one is independent.

| Feature | Variable(s) | What you need first |
|---|---|---|
| AI (receipt reading, assistant, voice transcription, setup) | `KRIYVEN_AI_PROVIDER=openai`, `KRIYVEN_OPENAI_API_KEY`, optional `KRIYVEN_OPENAI_MODEL` (vision-capable, e.g. `gpt-4.1-mini`), `KRIYVEN_OPENAI_TRANSCRIBE_MODEL` | OpenAI account with billing; set a monthly spend limit |
| Email | `KRIYVEN_EMAIL_PROVIDER=smtp`, `KRIYVEN_SMTP_*`, `KRIYVEN_EMAIL_FROM` | Any SMTP service (e.g. Brevo, Amazon SES, Zoho). Set SPF/DKIM on your domain |
| SMS / WhatsApp | `KRIYVEN_PHONE_PROVIDER=twilio`, `KRIYVEN_TWILIO_*` | Twilio account. India SMS: DLT entity + template registration. WhatsApp: approved sender; messages outside a 24-hour customer window need an approved template (`KRIYVEN_TWILIO_WHATSAPP_CONTENT_SID`, one variable) |
| Invoice payments | `KRIYVEN_PAYMENTS_PROVIDER=razorpay` | Each business connects **its own** Razorpay keys in Settings → Online payments and adds the shown webhook URL with event `payment_link.paid`. Money goes directly to the business |
| Subscription billing | `KRIYVEN_RAZORPAY_KEY_ID/SECRET/WEBHOOK_SECRET`, `KRIYVEN_RAZORPAY_PLAN_GROWTH/PRO` | Kriyven's own Razorpay account with Subscriptions enabled; create two monthly plans (₹499, ₹1499); webhook `<public url>/api/webhooks/razorpay/platform` with `subscription.*` events |
| Links in messages | `KRIYVEN_PUBLIC_URL` | The public HTTPS address of the app |
| Stored-secret encryption | `KRIYVEN_ENCRYPTION_KEY` | `openssl rand -base64 32`; required before any business connects Razorpay; never rotate without re-entering keys |
| Platform analytics | `KRIYVEN_PLATFORM_ADMINS` | Your email; you must also verify it from the link Kriyven sends |

Webhooks are verified with HMAC-SHA256 signatures and de-duplicated by event id, so provider retries are safe.
Payments are only recorded from verified webhooks — never from the browser returning from checkout.
