import { defineConfig } from '@playwright/test';

const frontendUrl = 'http://127.0.0.1:4200';

export default defineConfig({
  testDir: './e2e',
  outputDir: './test-results/playwright',
  reporter: 'list',
  fullyParallel: true,
  workers: 4,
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
      url: 'http://127.0.0.1:8080/api/v1/auth/session',
      reuseExistingServer: false,
      timeout: 180_000
    },
    {
      command: 'npm run start -- --host 127.0.0.1 --port 4200',
      url: frontendUrl,
      reuseExistingServer: false,
      timeout: 120_000,
      env: {
        NG_CLI_ANALYTICS: 'false'
      }
    }
  ]
});
