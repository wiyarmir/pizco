import { test, expect } from '@playwright/test';
import { openApp, requests, release, instance, FAULT, phase } from './helpers';

test('CORS allowed: preflight then POST, run completes', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  await openApp(page, { adapter: 'http', baseUrl: `${FAULT}/allowed/text/${id}/v1`, model: 'm', session: `s-${id}`, db: `db-${id}` });
  await page.getByTestId('prompt').fill('hi');
  await page.getByTestId('send').click();
  await expect(phase(page)).toHaveText('completed');
  await expect(page.getByTestId('streamed')).toHaveText('Hello world');
  const log = await requests('text', id);
  expect(log.map((r) => r.method)).toEqual(['OPTIONS', 'POST']);
  await context.close();
});

test('CORS denied: preflight rejected, zero POSTs, run fails as model_error', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  await openApp(page, { adapter: 'http', baseUrl: `${FAULT}/denied/text/${id}/v1`, model: 'm', session: `s-${id}`, db: `db-${id}` });
  await page.getByTestId('prompt').fill('hi');
  await page.getByTestId('send').click();
  await expect(phase(page)).toHaveText('failed');
  await expect(page.getByTestId('last-result')).toHaveText('model_error');
  const log = await requests('text', id);
  expect(log.map((r) => r.method)).toEqual(['OPTIONS']);
  await context.close();
});

test('streaming: the first delta is visible before the server releases the rest', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  await openApp(page, { adapter: 'http', baseUrl: `${FAULT}/allowed/streaming/${id}/v1`, model: 'm', session: `s-${id}`, db: `db-${id}` });
  await page.getByTestId('prompt').fill('hi');
  await page.getByTestId('send').click();
  await expect(page.getByTestId('streamed')).toHaveText('first');
  await expect(phase(page)).toHaveText('running');
  await release('streaming', id);
  await expect(phase(page)).toHaveText('completed');
  await expect(page.getByTestId('streamed')).toHaveText('first second');
  await context.close();
});
