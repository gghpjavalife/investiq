import { defineConfig } from '@playwright/test';

const frontendPort = process.env.INVESTIQ_E2E_FRONTEND_PORT ?? '4300';
const bffPort = process.env.INVESTIQ_E2E_BFF_PORT ?? '8180';
const frontendUrl = `http://127.0.0.1:${frontendPort}`;

export default defineConfig({
  testDir: './e2e',
  outputDir: './test-results/playwright',
  reporter: 'list',
  fullyParallel: false,
  workers: 1,
  forbidOnly: Boolean(process.env.CI),
  retries: 0,
  projects: [
    {
      name: 'chromium',
      use: {
        browserName: 'chromium'
      }
    }
  ],
  use: {
    baseURL: frontendUrl,
    headless: true,
    serviceWorkers: 'block',
    storageState: {
      cookies: [],
      origins: []
    },
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure'
  },
  webServer: [
    {
      command: 'node e2e/start-test-servers.mjs',
      url: `http://127.0.0.1:${bffPort}/api/v1/auth/session`,
      reuseExistingServer: false,
      timeout: 180_000
    },
    {
      command: `npm run start -- --host 127.0.0.1 --port ${frontendPort}`,
      url: frontendUrl,
      reuseExistingServer: false,
      timeout: 120_000,
      env: {
        NG_CLI_ANALYTICS: 'false',
        INVESTIQ_E2E_FRONTEND_PORT: frontendPort,
        INVESTIQ_E2E_BFF_PORT: bffPort
      }
    }
  ]
});
