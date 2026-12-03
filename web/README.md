# Kriyven web (PWA)

React + TypeScript + Vite progressive web app. Every business screen is generated from the business
configuration returned by the API — there is no industry-specific UI code.

## Commands (Node 22)

```powershell
npm install
npm run dev          # http://localhost:5173 — proxies /api to http://localhost:8080
npm run build        # type-check (tsc -b) + production build with service worker → dist/
npm run preview      # serve dist/ on :4173 (also proxies /api)
npm run lint         # tsc -b --noEmit
npm test             # Vitest unit/component tests
npm run test:e2e     # Playwright, Pixel 7 viewport (first: npx playwright install chromium)
```

Full-stack e2e against a running API (not mocked):

```powershell
# terminal 1: cd ..\api; .\gradlew.bat bootRun --args=--spring.profiles.active=local
$env:KRIYVEN_LIVE = '1'; npx playwright test e2e/live-api.spec.ts
```

To run the browser tests against the PWA served by your local Docker stack, run these commands
from `web/` after Compose starts. The live tests create fictional accounts and records in the local database.

```powershell
$env:KRIYVEN_E2E_BASE_URL = 'http://localhost:8080'
$env:KRIYVEN_LIVE = '1'
npm run test:e2e
```

## Structure

| Path | Purpose |
|---|---|
| `src/api/` | Typed API client (bearer token, problem+json → `ApiError`), contract types |
| `src/data/` | `DataSource` interface; `ApiDataSource` (live) and `DemoDataSource` (in-browser demo engine) |
| `src/config/` | Config helpers, client-side validation mirroring the server, safe formula evaluator |
| `src/components/` | `DynamicForm`, `FieldInput`, `FieldValue`, `WidgetView`, `ConfigSummary`, support chat |
| `src/workspace/` | Config-driven app shell and pages (dashboard, lists, record, approvals, notifications, reports, inventory, settings) |
| `src/pages/` | Landing, sign-up with AI onboarding, login, business picker, tutorials |
| `src/i18n/` | English / Hindi / Marathi UI strings (Hindi & Marathi fall back to English per key); business terminology overrides |
| `src/tutorials/` | Step-by-step tutorials, fully translated in all three languages |
| `src/demo/` | The fictional demo business (pure configuration + seed data) |

The same `WorkspaceRoutes` serve `/app/:businessId` (live API) and `/demo` (in-memory), so the demo is the real UI.

## Notes

* Hindi and Marathi cover navigation, landing, sign-up, login, common actions, validation and tutorials; remaining
  strings fall back to English and should be reviewed by native speakers before launch.
* Stock movements and record creation send an `Idempotency-Key` generated once per submission, so retrying after a
  network error never double-counts.
* In production the PWA is bundled into the API image and served from the same origin (see `../Dockerfile`).
