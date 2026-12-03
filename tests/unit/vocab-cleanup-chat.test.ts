// @vitest-environment node
import { it, expect, vi } from 'vitest';
vi.mock('node:fs', () => ({ default: {
  readFileSync: (file) => String(file).endsWith('settings.json') ? '{"groqApiKey":"test-only"}' : '{"total":0}',
  existsSync: () => true, mkdirSync: () => {}, writeFileSync: () => {},
} }));
import { chat } from '../../scripts/vocab-benchmark/run.mjs';
it('整理維持原temperature0.1，分類能明確傳0，不寫出金鑰', async () => {
  const fetch = vi.fn(async () => ({ status: 200, text: async () => '{"choices":[{"message":{"content":"完成"}}]}' }));
  vi.stubGlobal('fetch', fetch);
  try {
    await chat('system', 'user');
    await chat('system', 'user', 0);
    expect(JSON.parse(fetch.mock.calls[0][1].body).temperature).toBe(0.1);
    expect(JSON.parse(fetch.mock.calls[1][1].body).temperature).toBe(0);
  } finally { vi.unstubAllGlobals(); }
});
