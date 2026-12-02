// Run by package.test.mjs with Magpie's Bun: one follow-up, retried, through the scripted Codex.
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createCodexService } from '../../codex-host.mjs';
import { writePrivateJson } from '../../host.mjs';

const root = mkdtempSync(join(tmpdir(), 'magpie-codex-bun-'));
const threadId = '01a2170a-064d-7d82-8f33-92850da324de';
const operationId = 'a3f1c2d4-0000-4000-8000-000000000001';
mkdirSync(join(root, 'fake'));
mkdirSync(join(root, 'state'), { mode: 0o700 });
writeFileSync(join(root, 'fake', 'store.json'), JSON.stringify({ threads: [{ id: threadId, name: 'Sample', preview: '', cwd: '/tmp', updatedAt: 1, turns: [] }] }));
const codex = createCodexService({
  directory: join(root, 'state'), writeJson: writePrivateJson, enabled: true,
  env: { ...process.env, MAGPIE_CODEX_BIN: fileURLToPath(new URL('./fake-codex.mjs', import.meta.url)), FAKE_CODEX_DIR: join(root, 'fake') },
});
const events = [];
const session = { authorized: () => true, deviceId: () => 'device-a', push: (message) => events.push(message) };
const send = () => codex.handle({ type: 'codex.turn.send', operationId, threadId, text: 'hello' }, session);
try {
  await send();
  const deadline = Date.now() + 20000;
  while (!events.some((event) => event.state === 'completed')) {
    if (Date.now() > deadline) throw new Error('turn did not complete');
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
  const retried = await send();
  const turnStarts = readFileSync(join(root, 'fake', 'calls.jsonl'), 'utf8').split('\n').filter((line) => line.includes('"turn/start"')).length;
  // The retry replays the stream to this connection, so count each event once.
  const once = new Map(events.map((event) => [event.seq, event]));
  const text = [...once.values()].filter((event) => event.kind === 'delta').map((event) => event.text).join('');
  console.log(JSON.stringify({ runtime: process.versions.bun ? `bun ${process.versions.bun}` : `node ${process.versions.node}`, state: retried.state, duplicate: retried.duplicate, text, turnStarts }));
} finally {
  await codex.stop();
  rmSync(root, { recursive: true, force: true });
}
