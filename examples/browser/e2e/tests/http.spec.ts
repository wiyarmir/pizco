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

test('credentials over CORS: the bearer key reaches the server and follows the field', async ({ browser }) => {
  // Fixed non-secret literals only (R-314): the deterministic suite never carries a real key.
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  await openApp(page, { adapter: 'http', baseUrl: `${FAULT}/allowed/text/${id}/v1`, model: 'm', session: `s-${id}`, db: `db-${id}` });
  await page.getByTestId('api-key').fill('dummy-key-1');
  await page.getByTestId('prompt').fill('hi');
  await page.getByTestId('send').click();
  await expect(phase(page)).toHaveText('completed');
  const first = await requests('text', id);
  expect(first.map((r) => r.method)).toEqual(['OPTIONS', 'POST']);
  // Node lower-cases incoming header names.
  expect(String(first[0].headers['access-control-request-headers']).split(',').map((h) => h.trim())).toContain('authorization');
  expect(first[1].headers['authorization']).toBe('Bearer dummy-key-1');

  // R-288: the key is read at each request, so a changed field is what the next POST carries. The
  // revision is published only when a run finishes, so its change marks the second run's end.
  const revision = await page.getByTestId('revision').textContent();
  await page.getByTestId('api-key').fill('dummy-key-2');
  await page.getByTestId('prompt').fill('again');
  await page.getByTestId('send').click();
  await expect(page.getByTestId('revision')).not.toHaveText(revision!);
  await expect(phase(page)).toHaveText('completed');
  const posts = (await requests('text', id)).filter((r) => r.method === 'POST');
  expect(posts).toHaveLength(2);
  expect(posts[1].headers['authorization']).toBe('Bearer dummy-key-2');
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
