import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

export const fakeCodex = fileURLToPath(new URL('./fake-codex.mjs', import.meta.url));
export const threadA = '01a2170a-064d-7d82-8f33-92850da324de';
export const threadB = '01a2170a-6f81-7961-824d-e03cb3c3db86';
export const threadC = '01a2170a-acf8-7371-9074-4ac6319a0339';
// One protected text frame the Android client accepts: 8192 base64 characters.
export const PHONE_FRAME_JSON_BYTES = 6120;

export function thread(id, extra = {}) {
  return { id, name: null, preview: 'Sample session', cwd: '/tmp/sample-project', updatedAt: 1795682862, turns: [], ...extra };
}

/** A private state directory and a scripted Codex for one test. */
export function createLab(t, { scenario = {}, threads = [thread(threadA), thread(threadB), thread(threadC)] } = {}) {
  const root = mkdtempSync(join(tmpdir(), 'magpie-codex-test-'));
  const fake = join(root, 'fake');
  const state = join(root, 'state');
  mkdirSync(fake);
  mkdirSync(state, { mode: 0o700 });
  writeFileSync(join(fake, 'scenario.json'), JSON.stringify(scenario));
  writeFileSync(join(fake, 'store.json'), JSON.stringify({ threads }));
  const cleanups = [];
  t.after(async () => {
    for (const cleanup of cleanups.reverse()) await cleanup();
    rmSync(root, { recursive: true, force: true, maxRetries: 10, retryDelay: 100 });
  });
  return {
    root, fake, state,
    env: { ...process.env, MAGPIE_CODEX_BIN: fakeCodex, FAKE_CODEX_DIR: fake },
    onCleanup: (cleanup) => cleanups.push(cleanup),
    calls() {
      if (!existsSync(join(fake, 'calls.jsonl'))) return [];
      return readFileSync(join(fake, 'calls.jsonl'), 'utf8').trim().split('\n').map((line) => JSON.parse(line));
    },
    count(method) { return this.calls().filter((call) => call.method === method).length; },
    release() { writeFileSync(join(fake, 'release'), ''); },
    stored(threadId) { return JSON.parse(readFileSync(join(fake, 'store.json'), 'utf8')).threads.find((item) => item.id === threadId); },
  };
}

export async function until(check, timeoutMs = 5000) {
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    const value = await check();
    if (value) return value;
    if (Date.now() > deadline) throw new Error('Condition not reached in time');
    await new Promise((resolve) => setTimeout(resolve, 10));
  }
}

/** Rebuilds messages the way the phone does: pages arrive newest piece first. */
export function assembleHistory(pieces) {
  const entries = [];
  for (const piece of pieces.slice().reverse()) {
    const last = entries.at(-1);
    if (last && last.id === piece.id && last.turn === piece.turn) last.text += piece.text;
    else entries.push({ ...piece });
  }
  return entries;
}
