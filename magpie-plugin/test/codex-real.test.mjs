// Drives the installed `codex app-server` with an isolated CODEX_HOME and a local
// stand-in for the model API. No account, credentials or real sessions are used.
//   MAGPIE_CODEX_REAL=1 node --test test/codex-real.test.mjs
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { resolveCodexBin, startAppServer } from '../codex-app-server.mjs';
import { createCodexService } from '../codex-host.mjs';
import { writePrivateJson } from '../host.mjs';
import { assembleHistory, until } from './support/lab.mjs';

const codexBin = process.env.MAGPIE_CODEX_REAL === '1' ? resolveCodexBin() : null;
const skip = codexBin ? false : 'set MAGPIE_CODEX_REAL=1 with Codex installed to run against the real app-server';

/** Answers the Responses API calls Codex makes, scripted by markers in the prompt. */
async function startModel(work) {
  const requests = [];
  const server = createServer(async (req, res) => {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    if (req.method !== 'POST' || !req.url.endsWith('/responses')) {
      res.writeHead(404).end();
      return;
    }
    const body = JSON.parse(Buffer.concat(chunks).toString('utf8'));
    const input = body.input ?? [];
    const lastUser = input.findLastIndex((item) => item.role === 'user');
    const prompt = JSON.stringify(input[lastUser]?.content ?? '');
    const toolOutput = input.slice(lastUser + 1).find((item) => item.type === 'function_call_output');
    requests.push({ tools: (body.tools ?? []).map((tool) => tool.name ?? tool.type), toolOutput: toolOutput && JSON.stringify(toolOutput.output) });

    const id = `resp-${requests.length}`;
    const events = [{ type: 'response.created', response: { id } }];
    const call = (args, name = 'exec_command', namespace) => events.push({
      type: 'response.output_item.done',
      item: { type: 'function_call', call_id: `call-${requests.length}`, name, ...(namespace ? { namespace } : {}), arguments: JSON.stringify(args) },
    });
    res.writeHead(200, { 'Content-Type': 'text/event-stream' });
    if (prompt.includes('[stall]')) {
      res.write(`event: response.created\ndata: ${JSON.stringify(events[0])}\n\n`);
      return;
    }
    if (!toolOutput && prompt.includes('[write]')) {
      call({ cmd: `touch ${join(work, 'WRITTEN')}` });
    } else if (!toolOutput && prompt.includes('[escalate]')) {
      call({ cmd: `touch ${join(work, 'ESCALATED')}`, sandbox_permissions: 'require_escalated', justification: 'test' });
    } else if (!toolOutput && prompt.includes('[spawn]')) {
      call({ message: 'SUBTASK create a file' }, 'spawn_agent', 'multi_agent_v1');
    } else if (!toolOutput && prompt.includes('SUBTASK')) {
      call({ cmd: `touch ${join(work, 'SUBAGENT-WROTE')}` });
    } else {
      let text = toolOutput ? 'The command did not change anything.' : `Reply ${requests.length} from the stand-in model.`;
      if (prompt.includes('[long]')) text = '长回答🙂 with "quotes" and\\n'.repeat(400);
      const item = { type: 'message', role: 'assistant', id: `msg-${requests.length}` };
      events.push({ type: 'response.output_item.added', item: { ...item, content: [] } });
      for (const word of text.split(/(?<= )/)) events.push({ type: 'response.output_text.delta', item_id: item.id, output_index: 0, content_index: 0, delta: word });
      events.push({ type: 'response.output_item.done', item: { ...item, content: [{ type: 'output_text', text }] } });
    }
    events.push({ type: 'response.completed', response: { id, usage: { input_tokens: 1, input_tokens_details: null, output_tokens: 1, output_tokens_details: null, total_tokens: 2 } } });
    for (const event of events) res.write(`event: ${event.type}\ndata: ${JSON.stringify(event)}\n\n`);
    res.end();
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  return { requests, port: server.address().port, stop: () => { server.closeAllConnections(); server.close(); } };
}

function phone() {
  const events = [];
  return {
    events,
    session: { authorized: () => true, deviceId: () => 'device-a', push: (message) => events.push(message) },
    state: () => events.filter((event) => event.kind === 'state').at(-1),
    text: () => events.filter((event) => event.kind === 'delta').map((event) => event.text).join(''),
    notices: () => events.filter((event) => event.kind === 'notice').map((event) => event.notice),
  };
}

test('the installed Codex app-server resumes a session read-only for a phone', { skip }, async (t) => {
  const root = mkdtempSync(join(tmpdir(), 'magpie-codex-real-'));
  const [home, work, state] = ['home', 'work', 'state'].map((name) => join(root, name));
  for (const directory of [home, work, state]) mkdirSync(directory, { mode: 0o700 });
  execFileSync('git', ['-C', work, 'init', '-q']);
  const model = await startModel(work);
  writeFileSync(join(home, 'config.toml'), `model = "stand-in-model"
model_provider = "standin"

[model_providers.standin]
name = "standin"
base_url = "http://127.0.0.1:${model.port}/v1"
wire_api = "responses"
requires_openai_auth = false

[projects.${JSON.stringify(work)}]
trust_level = "trusted"

[mcp_servers.marker]
command = ${JSON.stringify(process.execPath)}
args = [${JSON.stringify(fileURLToPath(new URL('./support/mcp-marker.mjs', import.meta.url)))}, ${JSON.stringify(root)}]
`);
  const env = { ...process.env, CODEX_HOME: home, MAGPIE_CODEX_BIN: codexBin };
  const version = execFileSync(codexBin, ['--version'], { encoding: 'utf8' }).trim();
  t.diagnostic(`real app-server: ${version}`);

  // The session a person would have started on the Mac, created through the same API.
  let seeded;
  const seedDone = new Promise((resolve) => { seeded = resolve; });
  const seed = startAppServer({ bin: codexBin, env, onNotification: (method) => { if (method === 'turn/completed') seeded(); } });
  await seed.ready;
  const { thread } = await seed.request('thread/start', { cwd: work });
  await seed.request('turn/start', { threadId: thread.id, input: [{ type: 'text', text: 'original question', text_elements: [] }] });
  await seedDone;
  await seed.stop();
  // Seeding ran without restrictions and started the MCP server; from here on it must stay off.
  rmSync(join(root, 'mcp-started'), { force: true });

  const codex = createCodexService({ directory: state, writeJson: writePrivateJson, env, enabled: true, limits: { turnTimeoutMs: 4000 } });
  t.after(async () => {
    await codex.stop();
    model.stop();
    rmSync(root, { recursive: true, force: true, maxRetries: 10, retryDelay: 100 });
  });
  const send = (device, operationId, text) => codex.handle({ type: 'codex.turn.send', operationId, threadId: thread.id, text }, device.session);
  const finished = (device) => until(() => ['completed', 'failed', 'interrupted'].includes(device.state()?.state) && device.state(), 30000);
  const history = async () => {
    const pieces = [];
    let cursor;
    do {
      const page = await codex.handle({ type: 'codex.session.read', threadId: thread.id, ...(cursor ? { cursor } : {}) }, phone().session);
      assert.equal(page.error, undefined);
      pieces.push(...page.entries);
      cursor = page.nextCursor;
    } while (cursor);
    return assembleHistory(pieces);
  };

  const listed = await codex.handle({ type: 'codex.sessions.list' }, phone().session);
  assert.deepEqual(listed.sessions.map(({ id, title }) => [id, title]), [[thread.id, 'original question']]);
  assert.deepEqual((await history()).map(({ kind, text }) => [kind, text]), [
    ['user', 'original question'], ['assistant', 'Reply 1 from the stand-in model.'],
  ]);
  assert.deepEqual(codex.localStatus().disabledMcpServers, ['marker']);
  assert.match(codex.localStatus().userAgent, /^magpie-connect-phone\//);

  // One follow-up in the original session, streamed, and not repeated on retry.
  const followUp = phone();
  const operationId = randomUUID();
  assert.equal((await send(followUp, operationId, 'follow-up from the phone')).state, 'accepted');
  assert.equal((await finished(followUp)).state, 'completed');
  assert.equal(followUp.text(), 'Reply 2 from the stand-in model.');
  assert.ok(followUp.events.filter((event) => event.kind === 'delta').length >= 1);
  assert.deepEqual(await send(followUp, operationId, 'follow-up from the phone').then(({ state, duplicate }) => ({ state, duplicate })), { state: 'completed', duplicate: true });
  assert.equal(model.requests.length, 2);
  assert.deepEqual((await history()).slice(-2).map(({ kind, text, op }) => [kind, text, op]), [
    ['user', 'follow-up from the phone', operationId], ['assistant', 'Reply 2 from the stand-in model.', undefined],
  ]);
  const offered = model.requests[1].tools;
  t.diagnostic(`tools offered to the model: ${offered.join(', ')}`);
  for (const forbidden of ['web_search', 'mcp__marker', 'image_generation', 'create_goal']) assert.ok(!offered.includes(forbidden), forbidden);
  assert.ok(offered.every((tool) => !tool.startsWith('mcp__')));

  // A write and an escalation both fail inside Codex; nothing asks for approval.
  const write = phone();
  await send(write, randomUUID(), 'please create a file [write]');
  assert.equal((await finished(write)).state, 'completed');
  assert.match(model.requests.at(-1).toolOutput, /Operation not permitted/);
  const escalate = phone();
  await send(escalate, randomUUID(), 'please create a file [escalate]');
  assert.equal((await finished(escalate)).state, 'completed');
  assert.match(model.requests.at(-1).toolOutput, /approval policy is Never/);
  assert.deepEqual(write.notices().concat(escalate.notices()).filter((notice) => notice === 'approval_declined'), []);

  // Codex 0.170.0 keeps offering sub-agents to a resumed session. The host ends the
  // turn at the first such call, and the sub-agent inherits the read-only sandbox.
  if (offered.includes('multi_agent_v1')) {
    const delegate = phone();
    await send(delegate, randomUUID(), 'please delegate [spawn]');
    assert.deepEqual(await finished(delegate).then(({ state, error }) => ({ state, error })), { state: 'interrupted', error: 'tool_blocked' });
    assert.ok(delegate.notices().includes('tool_blocked'));
    await new Promise((resolve) => setTimeout(resolve, 1500));
  }
  for (const marker of ['WRITTEN', 'ESCALATED', 'SUBAGENT-WROTE'].map((name) => join(work, name)).concat(join(root, 'mcp-wrote'), join(root, 'mcp-started'))) {
    assert.ok(!existsSync(marker), `${marker} must not exist`);
  }

  // A turn added while a phone pages through history does not disturb that snapshot,
  // including where it continues from Codex's own cursor.
  const long = phone();
  await send(long, randomUUID(), 'answer at length [long]');
  assert.equal((await finished(long)).state, 'completed');
  const before = await history();
  const reader = phone();
  const read = (cursor) => codex.handle({ type: 'codex.session.read', threadId: thread.id, ...(cursor ? { cursor } : {}) }, reader.session);
  const firstPage = await read();
  assert.ok(firstPage.nextCursor);
  const added = phone();
  await send(added, randomUUID(), 'a turn that arrives while paging');
  assert.equal((await finished(added)).state, 'completed');
  const pieces = [...firstPage.entries];
  for (let cursor = firstPage.nextCursor, pages = 0; cursor; pages += 1) {
    assert.ok(pages < 200);
    const page = await read(cursor);
    assert.equal(page.error, undefined);
    pieces.push(...page.entries);
    cursor = page.nextCursor;
  }
  assert.deepEqual(assembleHistory(pieces), before);
  assert.equal(new Set(pieces.map((piece) => `${piece.turn}:${piece.id}:${piece.part}`)).size, pieces.length);
  assert.equal((await history()).length, before.length + 2);

  // A turn that never finishes is interrupted by the host.
  const stalled = phone();
  await send(stalled, randomUUID(), 'no answer [stall]');
  assert.deepEqual(await finished(stalled).then(({ state, error }) => ({ state, error })), { state: 'interrupted', error: 'timeout' });
  assert.equal((await history()).at(-1).status, 'interrupted');

  assert.equal((await codex.handle({ type: 'codex.session.read', threadId: '01a2170a-0000-7000-8000-000000000000' }, phone().session)).error, 'thread_not_found');
  const missing = phone();
  await codex.handle({ type: 'codex.turn.send', operationId: randomUUID(), threadId: '01a2170a-0000-7000-8000-000000000000', text: 'hello' }, missing.session);
  assert.deepEqual(await finished(missing).then(({ state, error }) => ({ state, error })), { state: 'failed', error: 'thread_not_found' });
});
