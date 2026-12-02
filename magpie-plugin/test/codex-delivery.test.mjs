import assert from 'node:assert/strict';
import { join } from 'node:path';
import { test } from 'node:test';
import { AppServerError, restrictedFeatures } from '../codex-app-server.mjs';
import { createCodexService } from '../codex-host.mjs';
import { writePrivateJson } from '../host.mjs';
import { createLab, thread, threadA, until } from './support/lab.mjs';

const operationId = 'd1111111-2222-4333-8444-555555555555';
const device = { authorized: () => true, deviceId: () => 'delivery-test', push() {} };

function pending(lab, createdAt = Date.now()) {
  writePrivateJson(join(lab.state, 'codex-operations.json'), {
    version: 1,
    operations: [{ id: operationId, deviceId: 'delivery-test', threadId: threadA,
      digest: 'test-only', state: 'accepted', createdAt, updatedAt: createdAt }],
  });
}
function service(lab, extra = {}) {
  const value = createCodexService({ directory: lab.state, writeJson: writePrivateJson,
    env: lab.env, enabled: true, ...extra });
  lab.onCleanup(() => value.stop());
  return value;
}
const get = (host) => host.handle({ type: 'codex.turn.get', operationId }, device);

// The target is outside the first ten pages. A bounded search is not evidence
// of absence; the next explicit check must continue, never resend the prompt.
test('reconciliation keeps delivery unknown at its page budget and continues on the next check', async (t) => {
  const time = Date.now();
  const turns = Array.from({ length: 105 }, (_, index) => ({
    id: `older-${index}`, status: 'completed', startedAt: Math.floor(time / 1000),
    items: [{ type: 'userMessage', id: `item-${index}`,
      clientId: index === 0 ? operationId : `other-${index}`,
      content: [{ type: 'text', text: 'synthetic history' }] }],
  }));
  const lab = createLab(t, { threads: [thread(threadA, { turns })] });
  pending(lab, time);
  const host = service(lab);
  const first = await get(host);
  assert.equal(first.state, 'unknown');
  assert.equal(first.error, 'delivery_unknown');
  assert.equal(lab.count('thread/turns/list'), 10);
  assert.equal(host.localStatus().activeTurns, 0);
  const second = await get(host);
  assert.equal(second.state, 'completed');
  assert.equal(second.turnId, 'older-0');
  assert.equal(lab.count('thread/turns/list'), 11);
  assert.equal(lab.count('turn/start'), 0);
});

test('a temporary reconciliation failure remains checkable after a lost send acknowledgement', async (t) => {
  const lab = createLab(t);
  let historyCalls = 0;
  let starts = 0;
  const spawnAppServer = () => {
    let running = true;
    return {
      ready: Promise.resolve({ userAgent: 'in-memory-delivery-test' }),
      isRunning: () => running,
      stop() { running = false; return Promise.resolve(); },
      async request(method) {
        switch (method) {
          case 'config/read': return { config: { web_search: 'disabled', notify: [],
            features: Object.fromEntries(restrictedFeatures.map((name) => [name, false])), mcp_servers: {} } };
          case 'thread/read': return { thread: { id: threadA, cwd: lab.root, status: { type: 'idle' } } };
          case 'thread/resume': return { thread: { id: threadA, status: { type: 'idle' } },
            approvalPolicy: 'never', approvalsReviewer: 'user', sandbox: { type: 'readOnly', networkAccess: false } };
          case 'turn/start': starts++; throw new AppServerError('agent_timeout');
          case 'thread/turns/list':
            historyCalls++;
            if (historyCalls === 1) throw new AppServerError('agent_timeout');
            return { data: [{ id: 'completed-original-turn', status: 'completed',
              items: [{ type: 'userMessage', clientId: operationId }] }], nextCursor: null };
          default: return {};
        }
      },
    };
  };
  const host = service(lab, { spawnAppServer });
  await host.handle({ type: 'codex.turn.send', threadId: threadA, operationId, text: 'synthetic follow-up' }, device);
  await until(() => historyCalls === 1);
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(host.localStatus().activeTurns, 0);
  const checked = await get(host);
  assert.equal(checked.state, 'completed');
  assert.equal(checked.turnId, 'completed-original-turn');
  assert.equal(historyCalls, 2);
  assert.equal(starts, 1);
});
