import { defineConfig, devices } from '@playwright/test';

const PORT = 4173;
const runningApp = process.env.KRIYVEN_E2E_BASE_URL;

export default defineConfig({
  testDir: './e2e',
  timeout: 30_000,
  reporter: 'list',
  use: {
    baseURL: runningApp || `http://localhost:${PORT}`,
    trace: 'retain-on-failure',
    // Service workers would bypass page.route() API mocks.
    serviceWorkers: 'block',
  },
  projects: [{ name: 'pixel-7', use: { ...devices['Pixel 7'] } }],
  webServer: runningApp ? undefined : {
    command: `npm run build && npm run preview -- --port ${PORT} --strictPort`,
    url: `http://localhost:${PORT}`,
    reuseExistingServer: !process.env.CI,
    timeout: 180_000,
  },
});
