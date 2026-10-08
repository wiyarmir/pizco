import { defineConfig } from '@playwright/test';

const live = !!process.env.PIZCO_LIVE;

export default defineConfig({
  testDir: './tests',
  retries: 0,
  workers: 1,
  globalSetup: './global-setup.ts',
  reporter: [['list'], ['json', { outputFile: 'test-results/report.json' }]],
  use: { baseURL: 'http://localhost:4173' },
  webServer: [
    { command: 'yarn static', url: 'http://localhost:4173/index.html', reuseExistingServer: false },
    { command: 'yarn fault', url: 'http://127.0.0.1:4174/__health', reuseExistingServer: false },
  ],
  projects: [
    {
      name: 'deterministic',
      testIgnore: /live\//,
      use: { trace: 'retain-on-failure', video: 'retain-on-failure', screenshot: 'only-on-failure' },
    },
    {
      name: 'live',
      testMatch: /live\/.*\.spec\.ts/,
      use: { trace: 'off', video: 'off', screenshot: 'off' },
    },
  ],
});
