import { defineConfig } from '@playwright/test';

export default defineConfig({
  testDir: './e2e',
  testMatch: 'shared-table-layout.spec.ts',
  outputDir: './test-results/layout-only',
  reporter: 'list',
  fullyParallel: false,
  workers: 1,
  projects: [
    {
      name: 'chromium',
      use: { browserName: 'chromium' },
    },
  ],
  use: {
    baseURL: 'http://localhost:4300',
    headless: true,
    serviceWorkers: 'block',
    trace: 'off',
  },
});
