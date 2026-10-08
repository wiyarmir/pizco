import { test, expect, type Page } from '@playwright/test';
import { openApp, instance, phase } from '../helpers';

// Opt-in: only live.sh sets PIZCO_LIVE. The deterministic project ignores this directory as well.
test.skip(!process.env.PIZCO_LIVE, 'PIZCO_LIVE not set');

// A locally served model is slow; every wait is bounded by this rather than by a sleep.
const LIVE = 180_000;
test.describe.configure({ timeout: 2 * LIVE });

// Base URL and model travel in the query string; the key only through the password field, so it
// is never in a URL, a log or the bundle. The live project records no trace, video or screenshot.
async function openLive(page: Page) {
  const id = instance();
  await openApp(page, {
    adapter: 'http',
    baseUrl: process.env.PIZCO_LIVE_BASE_URL ?? '',
    model: process.env.PIZCO_LIVE_MODEL ?? '',
    session: `s-${id}`,
    db: `db-${id}`,
  });
  await page.getByTestId('api-key').fill(process.env.PIZCO_LIVE_API_KEY ?? '');
}

// On failure Playwright writes the page's ARIA snapshot to error-context.md after the hooks run,
// and that snapshot includes a password field's value. Clearing the field here keeps the key out
// of it; live.sh then scans test-results for the key and fails if it is anywhere.
test.afterEach(async ({ page }) => {
  await page.getByTestId('api-key').fill('', { timeout: 5_000 }).catch(() => {});
});

async function send(page: Page, text: string) {
  await page.getByTestId('prompt').fill(text);
  await page.getByTestId('send').click();
}

test('live tool call: a prompt asking for a save calls the tool and leaves a ledger entry', async ({ page }) => {
  await openLive(page);
  await send(
    page,
    'Save dinner plan week-1 at base revision 0 for 2 servings with recipe veg-chickpea-curry. Use the save_plan tool.',
  );
  await expect(phase(page)).toHaveText('completed', { timeout: LIVE });
  await expect(page.getByTestId('ledger')).toHaveText('1');
  await expect(page.getByTestId('plan-revision')).toHaveText('1');
});

test('live streaming: text arrives before the run completes', async ({ page }) => {
  await openLive(page);
  // Records the phase at the moment the first delta is rendered, so a fast model cannot make a
  // buffered response look streamed.
  await page.evaluate(() => {
    const streamed = document.querySelector('[data-testid="streamed"]')!;
    const phaseEl = document.querySelector('[data-testid="phase"]')!;
    const w = window as unknown as { firstDeltaPhase?: string };
    new MutationObserver((_, observer) => {
      if (w.firstDeltaPhase === undefined && streamed.textContent) {
        w.firstDeltaPhase = phaseEl.textContent ?? '';
        observer.disconnect();
      }
    }).observe(streamed, { childList: true, characterData: true, subtree: true });
  });
  await send(page, 'In one short sentence, say what a dinner plan is for.');
  await expect(phase(page)).toHaveText('completed', { timeout: LIVE });
  await expect(page.getByTestId('streamed')).not.toHaveText('');
  const firstDeltaPhase = await page.evaluate(() => (window as unknown as { firstDeltaPhase?: string }).firstDeltaPhase);
  expect(firstDeltaPhase).toBe('running');
});

test('live cancellation after the first delta: cancelled, ledger unchanged', async ({ page }) => {
  await openLive(page);
  await send(page, 'Write a long, detailed explanation of how to plan a week of dinners. Do not call any tool.');
  await expect(page.getByTestId('streamed')).not.toHaveText('', { timeout: LIVE });
  await page.getByTestId('cancel').click();
  await expect(phase(page)).toHaveText('cancelled', { timeout: LIVE });
  await expect(page.getByTestId('ledger')).toHaveText('0');
});

test('live session recreation: the persisted revision reopens and the next run advances it', async ({ page }) => {
  await openLive(page);
  await send(page, 'Say hello.');
  await expect(phase(page)).toHaveText('completed', { timeout: LIVE });
  const revision = Number(await page.getByTestId('revision').textContent());
  await page.getByTestId('recreate').click();
  await expect(phase(page)).toHaveText('idle', { timeout: LIVE });
  await expect(page.getByTestId('revision')).toHaveText(String(revision));
  await send(page, 'Say hello again.');
  await expect(phase(page)).toHaveText('completed', { timeout: LIVE });
  expect(Number(await page.getByTestId('revision').textContent())).toBeGreaterThan(revision);
});
