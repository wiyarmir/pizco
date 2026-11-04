import { chromium } from '@playwright/test';
import { mkdir, writeFile } from 'node:fs/promises';

// Records the Chromium build the suite ran against; `playwright --version` is Playwright's own.
export default async function globalSetup() {
  const browser = await chromium.launch();
  try {
    await mkdir('test-results', { recursive: true });
    await writeFile('test-results/browser-version.txt', `${browser.version()}\n`);
  } finally {
    await browser.close();
  }
}
