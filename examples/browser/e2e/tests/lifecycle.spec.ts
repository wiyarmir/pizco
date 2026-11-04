import { test, expect, type Page } from '@playwright/test';
import { openApp, instance, FAULT, phase, release } from './helpers';

const post = (page: Page, msg: object) => page.evaluate((m) => window.postMessage(m, '*'), msg);
const hookResult = async (page: Page) => JSON.parse((await page.getByTestId('hook-result').textContent())!);

test('two-tab session CAS: one success, one conflict, winner stored', async ({ browser }) => {
  const context = await browser.newContext();
  const id = instance();
  const params = { adapter: 'scripted', script: 'text', session: `s-${id}`, db: `db-${id}` };
  const a = await context.newPage(); await openApp(a, params);
  const b = await context.newPage(); await openApp(b, params);
  const ra = await a.getByTestId('hook-read').textContent();
  const rb = await b.getByTestId('hook-read').textContent();
  expect(ra).toEqual(rb);
  const r = Number(ra);
  await Promise.all([post(a, { type: 'cas', marker: 'A' }), post(b, { type: 'cas', marker: 'B' })]);
  await expect(a.getByTestId('hook-result')).not.toHaveText('');
  await expect(b.getByTestId('hook-result')).not.toHaveText('');
  const [xa, xb] = [await hookResult(a), await hookResult(b)];
  const outcomes = [xa.outcome, xb.outcome].sort();
  expect(outcomes).toEqual(['conflict', 'ok']);
  const winner = xa.outcome === 'ok' ? 'A' : 'B';
  const ok = xa.outcome === 'ok' ? xa : xb;
  const conflict = xa.outcome === 'ok' ? xb : xa;
  expect(ok.revision).toBe(r + 1);
  expect(conflict.current).toBe(r + 1);
  const c = await context.newPage(); await openApp(c, params);
  await expect(c.getByTestId('hook-read')).toHaveText(String(r + 1));
  await expect(c.getByTestId('marker')).toHaveText(`marker:${winner}`);
  await context.close();
});

test('two-tab repository replay: same key commits once', async ({ browser }) => {
  const context = await browser.newContext();
  const id = instance();
  const params = { adapter: 'scripted', script: 'text', session: `s-${id}`, db: `db-${id}` };
  const a = await context.newPage(); await openApp(a, params);
  const b = await context.newPage(); await openApp(b, params);
  const cmd = { type: 'commit', key: `k-${id}`, planId: 'week-1', baseRevision: 0, servings: 2, recipeIds: ['veg-chickpea-curry'] };
  await Promise.all([post(a, cmd), post(b, cmd)]);
  await expect(a.getByTestId('hook-result')).not.toHaveText('');
  await expect(b.getByTestId('hook-result')).not.toHaveText('');
  const [xa, xb] = [await hookResult(a), await hookResult(b)];
  expect(xa).toEqual(xb);
  expect(xa.outcome).toBe('ok');
  const c = await context.newPage(); await openApp(c, params);
  await expect(c.getByTestId('ledger')).toHaveText('1');
  await expect(c.getByTestId('plan-revision')).toHaveText('1');
  await context.close();
});

test('reload recovery: committed-but-unpersisted write is recovered from the ledger once', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  const params = { adapter: 'scripted', script: 'save', session: `s-${id}`, db: `db-${id}`, gate: 'afterCommit' };
  await openApp(page, params);
  await page.getByTestId('prompt').fill('save it');
  await page.getByTestId('send').click();
  await expect(page.locator('main')).toHaveAttribute('data-ready', 'committed');
  await page.reload();
  await expect(page.locator('main')).toHaveAttribute('data-ready', 'checkpointed');
  await expect(phase(page)).toHaveText('recovery_required');
  await expect(page.getByTestId('ledger')).toHaveText('1');
  await page.getByTestId('recover').click();
  await expect(phase(page)).toHaveText('completed');
  await expect(page.getByTestId('ledger')).toHaveText('1');
  await expect(page.getByTestId('plan-revision')).toHaveText('1');
  await context.close();
});

test('reload persistence: completed run survives reload', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  const params = { adapter: 'scripted', script: 'save', session: `s-${id}`, db: `db-${id}` };
  await openApp(page, params);
  await page.getByTestId('prompt').fill('save it');
  await page.getByTestId('send').click();
  await expect(phase(page)).toHaveText('completed');
  const revision = await page.getByTestId('revision').textContent();
  await page.reload();
  await expect(page.locator('main')).toHaveAttribute('data-ready', 'checkpointed');
  await expect(page.getByTestId('revision')).toHaveText(revision!);
  await expect(page.getByTestId('ledger')).toHaveText('1');
  await expect(page.getByTestId('plan-revision')).toHaveText('1');
  await context.close();
});

test('cancellation after the first delta: no ledger entry, slot released', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  await openApp(page, { adapter: 'http', baseUrl: `${FAULT}/allowed/streaming/${id}/v1`, model: 'm', session: `s-${id}`, db: `db-${id}` });
  await page.getByTestId('prompt').fill('hi');
  await page.getByTestId('send').click();
  await expect(page.getByTestId('streamed')).toHaveText('first');
  await page.getByTestId('cancel').click();
  await expect(phase(page)).toHaveText('cancelled');
  await expect(page.getByTestId('ledger')).toHaveText('0');
  await page.getByTestId('send').click();
  await expect(phase(page)).toHaveText('running');
  await release('streaming', id);
  await expect(phase(page)).toHaveText('completed');
  await context.close();
});

test('session recreation: the new session starts from the persisted revision', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  await openApp(page, { adapter: 'scripted', script: 'save', session: `s-${id}`, db: `db-${id}` });
  await page.getByTestId('prompt').fill('save it');
  await page.getByTestId('send').click();
  await expect(phase(page)).toHaveText('completed');
  const revision = Number(await page.getByTestId('revision').textContent());
  await page.getByTestId('recreate').click();
  await expect(phase(page)).toHaveText('idle');
  await expect(page.getByTestId('revision')).toHaveText(String(revision));
  await page.getByTestId('prompt').fill('again');
  await page.getByTestId('send').click();
  await expect(phase(page)).toHaveText('completed');
  // The request-aware `save` script asks for a second, distinct save from the persisted revision
  // (baseRevision 1, servings 3): the recreated session performs another domain commit.
  await expect(page.getByTestId('ledger')).toHaveText('2');
  await expect(page.getByTestId('plan-revision')).toHaveText('2');
  await expect(page.getByTestId('revision')).not.toHaveText(String(revision));
  await context.close();
});

test('database open failure: a newer stored schema is reported, not deleted', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  const db = `db-${id}`;
  await page.goto('/index.html');
  // A schema newer than the app's (version 2 > PizcoDatabase.VERSION): the open must reject
  // with VersionError (R-313) and the page must say so instead of staying blank.
  await page.evaluate((name) => new Promise<void>((resolve, reject) => {
    const r = indexedDB.open(name, 2);
    r.onsuccess = () => { r.result.close(); resolve(); };
    r.onerror = () => reject(r.error);
  }), db);
  await page.goto(`/index.html?${new URLSearchParams({ adapter: 'scripted', script: 'text', session: `s-${id}`, db }).toString()}`);
  await expect(phase(page)).toHaveText('failed');
  await expect(page.getByTestId('last-result')).toHaveText('store_error');
  await expect(page.getByTestId('detail')).toContainText(`database '${db}' could not be opened: VersionError`);
  await expect(page.locator('main')).not.toHaveAttribute('data-ready', /.+/);
  const version = await page.evaluate((name) => new Promise<number>((resolve, reject) => {
    const r = indexedDB.open(name);
    r.onsuccess = () => { const v = r.result.version; r.result.close(); resolve(v); };
    r.onerror = () => reject(r.error);
  }), db);
  expect(version).toBe(2);
  await context.close();
});
