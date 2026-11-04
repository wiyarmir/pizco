import { expect, type Page, request } from '@playwright/test';

export const FAULT = 'http://127.0.0.1:4174';
export const instance = () => Math.random().toString(36).slice(2, 10);

export async function openApp(page: Page, params: Record<string, string>) {
  const q = new URLSearchParams(params).toString();
  await page.goto(`/index.html?${q}`);
  await expect(page.locator('main')).toHaveAttribute('data-ready', 'checkpointed');
}

export async function requests(script: string, instance: string) {
  const ctx = await request.newContext();
  try {
    const r = await ctx.get(`${FAULT}/__requests/${script}/${instance}`);
    return (await r.json()) as { method: string; path: string; headers: Record<string, string | string[] | undefined> }[];
  } finally {
    await ctx.dispose();
  }
}

export async function release(script: string, instance: string) {
  const ctx = await request.newContext();
  try {
    const r = await ctx.post(`${FAULT}/__release/${script}/${instance}`);
    expect(r.status()).toBe(204);
  } finally {
    await ctx.dispose();
  }
}

export const phase = (page: Page) => page.getByTestId('phase');
