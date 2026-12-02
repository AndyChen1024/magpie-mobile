import assert from 'node:assert/strict';
import { copyFileSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import { restrictedFeatures } from '../codex-app-server.mjs';
import { createCodexService, historyPieces, MAX_PROMPT_BYTES, splitText } from '../codex-host.mjs';
import { writePrivateJson } from '../host.mjs';
import { assembleHistory, createLab, PHONE_FRAME_JSON_BYTES, thread, threadA, threadB, threadC, until } from './support/lab.mjs';

const op1 = 'a3f1c2d4-0000-4000-8000-000000000001';
const op2 = 'a3f1c2d4-0000-4000-8000-000000000002';
const op3 = 'a3f1c2d4-0000-4000-8000-000000000003';

function service(lab, options = {}) {
  const created = createCodexService({
    directory: lab.state, writeJson: writePrivateJson, env: lab.env, enabled: true,
    ...options, limits: { deltaFlushMs: 5, interruptGraceMs: 300, ...options.limits },
  });
  lab.onCleanup(() => created.stop());
  return created;
}

/** Ends a service the way a crash would: the ledger stays as it was mid-turn. */
function crash(lab, codex) {
  const ledger = join(lab.state, 'codex-operations.json');
  copyFileSync(ledger, `${ledger}.crash`);
  codex.stop();
  copyFileSync(`${ledger}.crash`, ledger);
}

async function readAll(codex, device, threadId, firstPage) {
  const pieces = [...(firstPage?.entries ?? [])];
  let cursor = firstPage ? firstPage.nextCursor : undefined;
  let pages = firstPage ? 1 : 0;
  while (pages === 0 || cursor) {
    const page = await codex.handle({ type: 'codex.session.read', threadId, ...(cursor ? { cursor } : {}) }, device.session);
    assert.equal(page.error, undefined);
    assertFits(page);
    pieces.push(...page.entries);
    cursor = page.nextCursor;
    pages += 1;
    assert.ok(pages < 200, 'history paging does not end');
  }
  return { pieces, pages };
}

function phone(deviceId = 'device-a') {
  const events = [];
  let authorized = true;
  return {
    events,
    session: { authorized: () => authorized, deviceId: () => deviceId, push: (message) => events.push(message) },
    revoke() { authorized = false; },
    state: () => events.filter((event) => event.kind === 'state').at(-1),
    text: () => events.filter((event) => event.kind === 'delta').map((event) => event.text).join(''),
    notices: () => events.filter((event) => event.kind === 'notice').map((event) => event.notice),
  };
}

const sendTurn = (codex, device, operationId, text, threadId = threadA, extra = {}) => (
  codex.handle({ type: 'codex.turn.send', operationId, threadId, text, ...extra }, device.session)
);
const finished = (device) => until(() => ['completed', 'failed', 'interrupted'].includes(device.state()?.state) && device.state());

function assertFits(message) {
  const framed = { v: 1, type: 'result', id: 'x'.repeat(64), ...message };
  assert.ok(Buffer.byteLength(JSON.stringify(framed)) <= PHONE_FRAME_JSON_BYTES, 'message exceeds one phone frame');
}

test('a retried operationId runs one read-only turn and streams it in order', async (t) => {
  const lab = createLab(t);
  const codex = service(lab);
  const device = phone();

  const accepted = await sendTurn(codex, device, op1, 'hello');
  assert.deepEqual({ state: accepted.state, duplicate: accepted.duplicate }, { state: 'accepted', duplicate: false });
  assert.equal((await finished(device)).state, 'completed');
  assert.equal(device.text(), 'Echo: hello');
  assert.deepEqual(device.events.map((event) => event.seq), device.events.map((_, index) => index + 1));
  assert.deepEqual(device.events.filter((event) => event.kind === 'state').map((event) => event.state), ['running', 'completed']);

  const retried = await sendTurn(codex, device, op1, 'hello');
  assert.deepEqual({ state: retried.state, duplicate: retried.duplicate }, { state: 'completed', duplicate: true });
  await new Promise((resolve) => setTimeout(resolve, 50));
  assert.equal(lab.count('turn/start'), 1);

  const start = lab.calls().find((call) => call.method === 'turn/start').params;
  assert.equal(start.clientUserMessageId, op1);
  assert.deepEqual([start.approvalPolicy, start.approvalsReviewer], ['never', 'user']);
  assert.deepEqual(start.sandboxPolicy, { type: 'readOnly', networkAccess: false });
  const resume = lab.calls().find((call) => call.method === 'thread/resume').params;
  assert.deepEqual([resume.approvalPolicy, resume.approvalsReviewer, resume.sandbox], ['never', 'user', 'read-only']);
  assert.deepEqual([accepted.epoch, retried.epoch, device.events[0].epoch], [codex.epoch, codex.epoch, codex.epoch]);
  assert.equal(lab.stored(threadA).turns[0].items[0].clientId, op1);
});

test('concurrent duplicates share one turn; other payloads, devices and busy threads are refused', async (t) => {
  const lab = createLab(t);
  const codex = service(lab, { limits: { maxActiveTurns: 2 } });
  const first = phone();
  const second = phone();

  const results = await Promise.all([
    sendTurn(codex, first, op1, 'question [hold]'),
    sendTurn(codex, second, op1, 'question [hold]'),
  ]);
  assert.deepEqual(results.map((result) => result.duplicate).sort(), [false, true]);
  await until(() => first.state()?.state === 'running' && second.state()?.state === 'running');

  assert.equal((await sendTurn(codex, first, op1, 'another question')).error, 'operation_conflict');
  assert.equal((await sendTurn(codex, first, op1, 'question [hold]', threadB)).error, 'operation_conflict');
  assert.equal((await sendTurn(codex, phone('device-b'), op1, 'question [hold]')).error, 'operation_conflict');
  assert.equal((await sendTurn(codex, first, op2, 'second question')).error, 'thread_busy');

  const third = phone();
  assert.equal((await sendTurn(codex, third, op2, 'other thread [hold]', threadB)).state, 'accepted');
  assert.equal((await sendTurn(codex, third, op3, 'third thread', threadC)).error, 'host_busy');

  lab.release();
  assert.equal((await finished(first)).state, 'completed');
  assert.equal((await finished(second)).state, 'completed');
  assert.equal(first.text(), second.text());
  assert.equal(lab.calls().filter((call) => call.method === 'turn/start' && call.params.clientUserMessageId === op1).length, 1);
  assert.equal(lab.count('turn/start'), 2);
});

test('a reconnecting phone gets the events it missed and never a second turn', async (t) => {
  const lab = createLab(t);
  const codex = service(lab);
  const before = phone();

  await sendTurn(codex, before, op1, 'question [hold]');
  await until(() => before.state()?.state === 'running');
  const seen = before.events.at(-1).seq;
  codex.detach(before.session);
  lab.release();
  await until(() => lab.stored(threadA).turns[0].status === 'completed');
  await new Promise((resolve) => setTimeout(resolve, 50));
  assert.equal(before.events.at(-1).seq, seen, 'a detached connection receives nothing');

  const after = phone();
  const status = await codex.handle({ type: 'codex.turn.get', operationId: op1, afterSeq: seen, epoch: before.events[0].epoch }, after.session);
  assert.deepEqual({ state: status.state, replay: status.replay }, { state: 'completed', replay: 'complete' });
  assert.equal(after.events[0].seq, seen + 1);
  assert.equal(after.events.at(-1).seq, status.lastSeq);
  assert.equal(after.text(), 'Echo: question [hold]');
  // Without a position from this run, the whole stream is replayed.
  const whole = phone();
  await codex.handle({ type: 'codex.turn.get', operationId: op1, afterSeq: seen, epoch: 'another-run' }, whole.session);
  assert.deepEqual(whole.events.map((event) => event.seq), Array.from({ length: status.lastSeq }, (_, index) => index + 1));

  assert.equal((await codex.handle({ type: 'codex.turn.get', operationId: op1 }, phone('device-b').session)).error, 'unknown_operation');
  assert.equal((await codex.handle({ type: 'codex.turn.get', operationId: op2 }, after.session)).error, 'unknown_operation');
  assert.equal(lab.count('turn/start'), 1);
});

test('after a host restart the recorded operation is reconciled from history, not run again', async (t) => {
  const lab = createLab(t);
  const firstHost = service(lab);
  const device = phone();
  await sendTurn(firstHost, device, op1, 'question [hold]');
  await until(() => device.state()?.state === 'running');
  const seen = device.events.at(-1).seq;
  crash(lab, firstHost);

  const secondHost = service(lab);
  const later = phone();
  // The phone still holds a position in the first run's stream.
  const status = await secondHost.handle({ type: 'codex.turn.get', operationId: op1, afterSeq: seen + 5, epoch: firstHost.epoch }, later.session);
  assert.deepEqual({ state: status.state, error: status.error }, { state: 'interrupted', error: 'host_restarted' });
  assert.equal(status.replay, 'unavailable');
  assert.notEqual(status.epoch, firstHost.epoch);
  // The new run's events start again at 1 and reach the phone despite its old position.
  assert.deepEqual(later.events.map(({ seq, epoch, state }) => ({ seq, epoch, state })), [{ seq: 1, epoch: secondHost.epoch, state: 'interrupted' }]);
  // What the phone shows now comes from the session history, where the message is.
  const { pieces } = await readAll(secondHost, later, threadA);
  assert.deepEqual(assembleHistory(pieces).map(({ kind, op, status: turnStatus }) => ({ kind, op, turnStatus })), [
    { kind: 'user', op: op1, turnStatus: undefined }, { kind: 'status', op: undefined, turnStatus: 'inProgress' },
  ]);
  const retried = await sendTurn(secondHost, later, op1, 'question [hold]');
  assert.deepEqual({ state: retried.state, duplicate: retried.duplicate }, { state: 'interrupted', duplicate: true });
  assert.equal(lab.count('turn/start'), 1);
});

test('a retry that arrives first after a restart is settled from history as well', async (t) => {
  const lab = createLab(t);
  const firstHost = service(lab);
  const device = phone();
  await sendTurn(firstHost, device, op1, 'question [hold]');
  await until(() => device.state()?.state === 'running');
  crash(lab, firstHost);

  const secondHost = service(lab);
  const later = phone();
  const retried = await sendTurn(secondHost, later, op1, 'question [hold]');
  assert.deepEqual({ state: retried.state, duplicate: retried.duplicate, replay: retried.replay }, { state: 'unknown', duplicate: true, replay: 'unavailable' });
  assert.deepEqual(await finished(later).then(({ state, error }) => ({ state, error })), { state: 'interrupted', error: 'host_restarted' });
  assert.equal(lab.count('turn/start'), 1);

  // A record nobody asks about leaves the ledger once its idempotency window has passed.
  const abandoned = createLab(t);
  let clock = 1_800_000_000_000;
  const before = service(abandoned, { now: () => clock });
  const other = phone();
  await sendTurn(before, other, op1, 'question [hold]');
  await until(() => other.state()?.state === 'running');
  crash(abandoned, before);
  clock += 31 * 24 * 60 * 60 * 1000;
  const after = service(abandoned, { now: () => clock, limits: { maxOperations: 1 } });
  assert.equal((await sendTurn(after, other, op2, 'new work', threadB)).state, 'accepted');
});

test('an operation the host accepted but never passed to Codex stays unexecuted after a restart', async (t) => {
  const lab = createLab(t, { scenario: { hold: ['thread/resume'] } });
  const firstHost = service(lab);
  const device = phone();
  assert.equal((await sendTurn(firstHost, device, op1, 'question')).state, 'accepted');
  await until(() => lab.count('thread/resume') === 1);
  crash(lab, firstHost);

  const secondHost = service(lab);
  const status = await secondHost.handle({ type: 'codex.turn.get', operationId: op1 }, device.session);
  assert.deepEqual({ state: status.state, error: status.error, replay: status.replay }, { state: 'failed', error: 'not_delivered', replay: 'unavailable' });
  assert.equal((await sendTurn(secondHost, device, op1, 'question')).duplicate, true);
  assert.deepEqual(assembleHistory((await readAll(secondHost, device, threadA)).pieces), []);
  lab.release();
  await new Promise((resolve) => setTimeout(resolve, 100));
  assert.equal(lab.count('turn/start'), 0);
});

test('losing Codex while a turn starts is resolved from the stored user message', async (t) => {
  const lab = createLab(t);
  const codex = service(lab);

  const lost = phone();
  await sendTurn(codex, lost, op1, 'question [lost]');
  assert.deepEqual(await finished(lost).then(({ state, error }) => ({ state, error })), { state: 'failed', error: 'not_delivered' });

  const saved = phone();
  await sendTurn(codex, saved, op2, 'question [lost-after-save]', threadB);
  assert.deepEqual(await finished(saved).then(({ state, error }) => ({ state, error })), { state: 'interrupted', error: 'host_restarted' });

  const crashed = phone();
  await sendTurn(codex, crashed, op3, 'question [exit]', threadC);
  assert.deepEqual(await finished(crashed).then(({ state, error }) => ({ state, error })), { state: 'interrupted', error: 'agent_exited' });

  assert.equal(lab.count('turn/start'), 3);
  assert.equal(lab.stored(threadA).turns.length, 0);
});

test('approval requests are declined and unexpected tools end the turn', async (t) => {
  const lab = createLab(t);
  const codex = service(lab);

  const approvals = phone();
  await sendTurn(codex, approvals, op1, 'please write [approval]');
  assert.equal((await finished(approvals)).state, 'completed');
  assert.deepEqual(approvals.notices(), ['approval_declined', 'approval_declined']);
  assert.equal(approvals.text(), 'declined');
  assert.deepEqual(lab.calls().find((call) => call.decisions).decisions, [
    { decision: 'decline' }, { action: 'decline', content: null, _meta: null },
  ]);

  const tool = phone();
  await sendTurn(codex, tool, op2, 'use a tool [mcp]', threadB);
  assert.deepEqual(await finished(tool).then(({ state, error }) => ({ state, error })), { state: 'interrupted', error: 'tool_blocked' });
  assert.deepEqual(tool.notices(), ['tool_blocked']);
  assert.equal(lab.count('turn/interrupt'), 1);

  const command = phone();
  await sendTurn(codex, command, op3, 'list files [command]', threadC);
  assert.equal((await finished(command)).state, 'completed');
  assert.deepEqual(command.notices(), ['command']);
});

test('MCP servers are disabled, and a turn is refused when that cannot be confirmed', async (t) => {
  const project = '/tmp/sample-project';
  const lab = createLab(t, { scenario: { mcpServers: ['marker'], projectMcpServers: { [project]: ['project_tools'] } } });
  const codex = service(lab);
  const device = phone();
  await sendTurn(codex, device, op1, 'hello');
  assert.equal((await finished(device)).state, 'completed');

  const starts = lab.calls().filter((call) => call.start).map((call) => call.start);
  assert.equal(starts.length, 3);
  for (const args of starts) {
    assert.equal(args[0], 'app-server');
    assert.ok(args.includes('web_search="disabled"'));
    assert.ok(args.includes('notify=[]'));
    for (const feature of restrictedFeatures) assert.ok(args.includes(`features.${feature}=false`));
  }
  for (const feature of ['apps', 'plugins', 'hooks', 'multi_agent', 'computer_use', 'browser_use', 'memories']) assert.ok(restrictedFeatures.includes(feature));
  assert.ok(!starts[0].includes('mcp_servers.marker.enabled=false'));
  assert.ok(starts[1].includes('mcp_servers.marker.enabled=false'));
  assert.ok(starts[2].includes('mcp_servers.marker.enabled=false') && starts[2].includes('mcp_servers.project_tools.enabled=false'));
  assert.deepEqual(codex.localStatus().disabledMcpServers, ['marker', 'project_tools']);

  for (const scenario of [{ mcpServers: ['marker'], ignoreDisable: true }, { mcpServers: ['bad name'] }, { featureStaysOn: 'hooks' }]) {
    const unsafe = createLab(t, { scenario });
    const refused = service(unsafe);
    const other = phone();
    assert.equal((await refused.handle({ type: 'codex.sessions.list' }, other.session)).error, 'codex_tools_not_restricted');
    await sendTurn(refused, other, op1, 'hello');
    assert.deepEqual(await finished(other).then(({ state, error }) => ({ state, error })), { state: 'failed', error: 'codex_tools_not_restricted' });
    assert.equal(unsafe.count('turn/start'), 0);
  }

  for (const scenario of [{ ignorePolicy: true }, { ignoreReviewer: true }]) {
    const lenient = createLab(t, { scenario });
    const unverified = phone();
    await sendTurn(service(lenient), unverified, op1, 'hello');
    assert.deepEqual(await finished(unverified).then(({ state, error }) => ({ state, error })), { state: 'failed', error: 'policy_not_applied' });
    assert.equal(lenient.count('turn/start'), 0);
  }
});

test('stopping the shared Codex process settles every active operation', async (t) => {
  const lab = createLab(t);
  const codex = service(lab, { limits: { startTimeoutMs: 80 } });
  const healthy = phone();
  await sendTurn(codex, healthy, op1, 'still working [hold]');
  await until(() => healthy.state()?.state === 'running');

  // Codex never answers this turn/start, so the host ends the process to find out.
  const silent = phone();
  await sendTurn(codex, silent, op2, 'no reply [silent]', threadB);
  assert.deepEqual(await finished(silent).then(({ state, error }) => ({ state, error })), { state: 'failed', error: 'not_delivered' });
  assert.deepEqual(await finished(healthy).then(({ state, error }) => ({ state, error })), { state: 'interrupted', error: 'agent_exited' });
  assert.equal(codex.localStatus().activeTurns, 0);
  const listed = await codex.handle({ type: 'codex.sessions.list' }, healthy.session);
  assert.ok(listed.sessions.every((session) => session.busy === false));

  // Both threads accept work again, and a deliberate stop settles two turns at once.
  const again = [phone(), phone()];
  await sendTurn(codex, again[0], op3, 'first [hold]');
  await sendTurn(codex, again[1], 'a3f1c2d4-0000-4000-8000-000000000004', 'second [hold]', threadB);
  await until(() => again.every((device) => device.state()?.state === 'running'));
  codex.configure({ enabled: false });
  for (const device of again) {
    assert.deepEqual(await finished(device).then(({ state, error }) => ({ state, error })), { state: 'interrupted', error: 'codex_disabled' });
  }
  assert.equal(codex.localStatus().activeTurns, 0);
  const ledger = JSON.parse(readFileSync(join(lab.state, 'codex-operations.json'), 'utf8'));
  assert.ok(ledger.operations.every((operation) => ['failed', 'interrupted'].includes(operation.state)));
});

test('a full ledger refuses new operations rather than forgetting one it must still deduplicate', async (t) => {
  const lab = createLab(t);
  let clock = 1_800_000_000_000;
  const day = 24 * 60 * 60 * 1000;
  const codex = service(lab, { now: () => clock, limits: { maxOperations: 2, operationRetentionMs: 30 * day } });
  const device = phone();
  for (const [operationId, threadId] of [[op1, threadA], [op2, threadB]]) {
    const each = phone();
    await sendTurn(codex, each, operationId, 'hello', threadId);
    assert.equal((await finished(each)).state, 'completed');
  }

  clock += 29 * day;
  assert.equal((await sendTurn(codex, device, op3, 'new work', threadC)).error, 'operation_limit');
  // The oldest record is still honoured, so its retry cannot run a second turn.
  assert.deepEqual(await sendTurn(codex, device, op1, 'hello').then(({ state, duplicate }) => ({ state, duplicate })), { state: 'completed', duplicate: true });
  assert.equal(lab.count('turn/start'), 2);

  clock += 2 * day;
  const later = phone();
  assert.equal((await sendTurn(codex, later, op3, 'new work', threadC)).state, 'accepted');
  assert.equal((await finished(later)).state, 'completed');
  assert.equal((await codex.handle({ type: 'codex.turn.get', operationId: op1 }, device.session)).error, 'unknown_operation');
  assert.equal(lab.count('turn/start'), 3);
});

test('a thread that is active in Codex is reported busy and takes no follow-up', async (t) => {
  const lab = createLab(t, { scenario: { activeThreads: [threadA] } });
  const codex = service(lab);
  const device = phone();
  const listed = await codex.handle({ type: 'codex.sessions.list' }, device.session);
  assert.deepEqual(listed.sessions.map(({ id, busy }) => [id, busy]).sort(), [[threadA, true], [threadB, false], [threadC, false]].sort());
  await sendTurn(codex, device, op1, 'hello');
  assert.deepEqual(await finished(device).then(({ state, error }) => ({ state, error })), { state: 'failed', error: 'thread_busy' });
  assert.equal(lab.count('thread/resume') + lab.count('turn/start'), 0);

  const racing = createLab(t, { scenario: { activeAfterResume: true } });
  const other = phone();
  await sendTurn(service(racing), other, op1, 'hello');
  assert.deepEqual(await finished(other).then(({ state, error }) => ({ state, error })), { state: 'failed', error: 'thread_busy' });
  assert.equal(racing.count('turn/start'), 0);
});

test('history pages come from one snapshot, so a new turn cannot shift, repeat or drop pieces', async (t) => {
  const longReply = '很长的回答🙂 with "quotes"\n'.repeat(600);
  const turns = Array.from({ length: 5 }, (_, index) => ({
    id: `turn-${index + 1}`, status: 'completed', error: null, startedAt: index + 1, items: [
      { type: 'userMessage', id: `u${index + 1}`, clientId: null, content: [{ type: 'text', text: `question ${index + 1}` }] },
      { type: 'agentMessage', id: `a${index + 1}`, text: index === 4 ? longReply : `answer ${index + 1}` },
    ],
  }));
  const lab = createLab(t, { threads: [thread(threadA, { turns })] });
  const codex = service(lab);
  const device = phone();
  const expected = turns.flatMap((turn, index) => [['user', `question ${index + 1}`], ['assistant', index === 4 ? longReply : `answer ${index + 1}`]]);
  const addTurn = (number) => {
    const stored = { threads: [lab.stored(threadA)] };
    stored.threads[0].turns.push({ id: `turn-${number}`, status: 'completed', error: null, startedAt: number, items: [
      { type: 'userMessage', id: `u${number}`, clientId: null, content: [{ type: 'text', text: `question ${number}` }] },
      { type: 'agentMessage', id: `a${number}`, text: 'x'.repeat(9000) },
    ] });
    writeFileSync(join(lab.fake, 'store.tmp'), JSON.stringify(stored));
    renameSync(join(lab.fake, 'store.tmp'), join(lab.fake, 'store.json'));
  };

  // A turn arrives in the middle of the long newest message.
  const first = await codex.handle({ type: 'codex.session.read', threadId: threadA }, device.session);
  assert.ok(first.nextCursor && first.entries.every((piece) => piece.id === 'a5'));
  addTurn(6);
  const repeated = await codex.handle({ type: 'codex.session.read', threadId: threadA, cursor: first.nextCursor }, device.session);
  const { pieces, pages } = await readAll(codex, device, threadA, first);
  assert.ok(pages > 4);
  assert.deepEqual(assembleHistory(pieces).map(({ kind, text }) => [kind, text]), expected);
  assert.equal(new Set(pieces.map((piece) => `${piece.id}:${piece.part}`)).size, pieces.length);
  assert.deepEqual(repeated.entries, pieces.slice(first.entries.length, first.entries.length + repeated.entries.length));

  // Another turn arrives exactly between two segments of the snapshot.
  let page = await codex.handle({ type: 'codex.session.read', threadId: threadA }, device.session);
  const second = [...page.entries];
  while (page.nextCursor && !second.some((piece) => piece.turn === 'turn-5' && piece.id === 'u5')) {
    page = await codex.handle({ type: 'codex.session.read', threadId: threadA, cursor: page.nextCursor }, device.session);
    second.push(...page.entries);
  }
  addTurn(7);
  const boundary = page.nextCursor;
  const older = await codex.handle({ type: 'codex.session.read', threadId: threadA, cursor: boundary }, device.session);
  assert.deepEqual(await codex.handle({ type: 'codex.session.read', threadId: threadA, cursor: boundary }, device.session), older);
  const rest = await readAll(codex, device, threadA, older);
  assert.deepEqual(assembleHistory([...second, ...rest.pieces]).map(({ kind, text }) => [kind, text]), [
    ...expected, ['user', 'question 6'], ['assistant', 'x'.repeat(9000)],
  ]);

  // A fresh read is a new snapshot and shows everything.
  assert.equal(assembleHistory((await readAll(codex, device, threadA)).pieces).length, 14);

  // A cursor belongs to one device, one thread and a limited time.
  assert.equal((await codex.handle({ type: 'codex.session.read', threadId: threadA, cursor: first.nextCursor }, phone('device-b').session)).error, 'cursor_expired');
  assert.equal((await codex.handle({ type: 'codex.session.read', threadId: threadB, cursor: first.nextCursor }, device.session)).error, 'cursor_expired');
  const brief = service(createLab(t, { threads: [thread(threadA, { turns })] }), { limits: { snapshotTtlMs: 1 } });
  const expiring = await brief.handle({ type: 'codex.session.read', threadId: threadA }, device.session);
  await new Promise((resolve) => setTimeout(resolve, 10));
  assert.equal((await brief.handle({ type: 'codex.session.read', threadId: threadA, cursor: expiring.nextCursor }, device.session)).error, 'cursor_expired');
});

test('a turn that outlives the limit is interrupted', async (t) => {
  const lab = createLab(t);
  const codex = service(lab, { limits: { turnTimeoutMs: 60 } });
  const device = phone();
  await sendTurn(codex, device, op1, 'never ends [hang]');
  assert.deepEqual(await finished(device).then(({ state, error }) => ({ state, error })), { state: 'interrupted', error: 'timeout' });
  assert.equal(lab.count('turn/interrupt'), 1);
  assert.equal((await sendTurn(codex, device, op2, 'next')).state, 'accepted');
});

test('Codex stays off until enabled locally, and malformed requests start nothing', async (t) => {
  const lab = createLab(t);
  const codex = service(lab, { enabled: false });
  const device = phone();
  assert.deepEqual(await codex.handle({ type: 'codex.status' }, device.session), {
    protocol: 1, enabled: false, readOnly: true, approvals: 'declined', maxPromptBytes: MAX_PROMPT_BYTES,
  });
  assert.equal((await codex.handle({ type: 'codex.sessions.list' }, device.session)).error, 'codex_disabled');
  assert.equal((await codex.handle({ type: 'codex.session.read', threadId: threadA }, device.session)).error, 'codex_disabled');
  assert.equal((await sendTurn(codex, device, op1, 'hello')).error, 'codex_disabled');
  assert.deepEqual(lab.calls(), []);

  codex.configure({ enabled: true });
  for (const [operationId, threadId, text] of [
    ['short', threadA, 'hello'], [op1, 'not-a-thread', 'hello'], [op1, threadA, '   '],
    [op1, threadA, 'x'.repeat(MAX_PROMPT_BYTES + 1)], [op1, threadA, 42], [op1, threadA, 'nul\u0000'],
  ]) {
    assert.equal((await sendTurn(codex, device, operationId, text, threadId)).error, 'invalid_request');
  }
  assert.equal((await codex.handle({ type: 'codex.session.read', threadId: '../etc' }, device.session)).error, 'invalid_request');
  assert.equal((await codex.handle({ type: 'codex.session.read', threadId: threadA, cursor: 'e30' }, device.session)).error, 'invalid_request');
  assert.equal((await codex.handle({ type: 'codex.unknown' }, device.session)).error, 'unsupported_request');
  assert.equal(lab.count('turn/start'), 0);

  const missing = '01a2170a-0000-7000-8000-000000000000';
  await sendTurn(codex, device, op1, 'hello', missing);
  assert.deepEqual(await finished(device).then(({ state, error }) => ({ state, error })), { state: 'failed', error: 'thread_not_found' });
  assert.equal((await codex.handle({ type: 'codex.session.read', threadId: missing }, device.session)).error, 'thread_not_found');

  const running = phone();
  await sendTurn(codex, running, op2, 'question [hold]');
  await until(() => running.state()?.state === 'running');
  codex.configure({ enabled: false });
  assert.deepEqual(await finished(running).then(({ state, error }) => ({ state, error })), { state: 'interrupted', error: 'codex_disabled' });
  assert.equal((await sendTurn(codex, running, op3, 'hello')).error, 'codex_disabled');
});

test('a revoked device stops receiving events for its own operation', async (t) => {
  const lab = createLab(t);
  const codex = service(lab);
  const device = phone();
  await sendTurn(codex, device, op1, 'question [hold]');
  await until(() => device.state()?.state === 'running');
  const seen = device.events.length;
  device.revoke();
  lab.release();
  await until(() => lab.stored(threadA).turns[0].status === 'completed');
  await new Promise((resolve) => setTimeout(resolve, 50));
  assert.equal(device.events.length, seen);
});

test('session lists, history pages and stream events each fit one phone frame', async (t) => {
  const longReply = '多字节🙂 "quoted" \\ line\n'.repeat(700);
  const threads = Array.from({ length: 23 }, (_, index) => thread(
    `01a2170a-064d-7d82-8f33-${String(index).padStart(12, '0')}`,
    { name: index % 2 ? null : '会话标题🙂'.repeat(40), preview: '\u0007 first line\nsecond '.repeat(30), cwd: `/tmp/${'深层目录/'.repeat(40)}`, updatedAt: 1795682862 - index },
  ));
  threads.push(thread(threadA, {
    updatedAt: 1,
    turns: [
      { id: 'turn-1', status: 'completed', error: null, startedAt: 1, items: [
        { type: 'userMessage', id: 'u1', clientId: op1, content: [{ type: 'text', text: 'first question' }, { type: 'localImage', path: '/tmp/a.png' }] },
        { type: 'reasoning', id: 'r1', summary: ['hidden'], content: [] },
        { type: 'commandExecution', id: 'c1', command: "/bin/zsh -lc 'ls'", status: 'completed' },
        { type: 'agentMessage', id: 'a1', text: longReply },
      ] },
      { id: 'turn-2', status: 'failed', error: { message: 'model unavailable' }, startedAt: 2, items: [
        { type: 'userMessage', id: 'u2', clientId: null, content: [{ type: 'text', text: 'second question' }] },
      ] },
      { id: 'turn-3', status: 'completed', error: null, startedAt: 3, items: [
        { type: 'userMessage', id: 'u3', clientId: null, content: [{ type: 'text', text: 'third question' }] },
        { type: 'agentMessage', id: 'a3', text: 'short answer' },
      ] },
    ],
  }));
  const lab = createLab(t, { threads });
  const codex = service(lab);
  const device = phone();

  const listed = [];
  let cursor;
  do {
    const page = await codex.handle({ type: 'codex.sessions.list', ...(cursor ? { cursor } : {}) }, device.session);
    assert.equal(page.error, undefined);
    assertFits(page);
    listed.push(...page.sessions);
    cursor = page.nextCursor;
  } while (cursor);
  assert.equal(listed.length, 24);
  assert.equal(listed[0].id, threads[0].id);
  assert.ok(!/[\u0000-\u001f]/.test(listed[1].title));

  const pieces = [];
  cursor = undefined;
  let pages = 0;
  do {
    const page = await codex.handle({ type: 'codex.session.read', threadId: threadA, ...(cursor ? { cursor } : {}) }, device.session);
    assert.equal(page.error, undefined);
    assertFits(page);
    pieces.push(...page.entries);
    cursor = page.nextCursor;
    pages += 1;
  } while (cursor);
  assert.ok(pages > 3);
  assert.deepEqual(assembleHistory(pieces).map(({ kind, text, op, status, activity }) => ({ kind, text, op, status, activity })), [
    { kind: 'user', text: 'first question\n[localImage]', op: op1, status: undefined, activity: undefined },
    { kind: 'activity', text: "/bin/zsh -lc 'ls'", op: undefined, status: undefined, activity: 'command' },
    { kind: 'assistant', text: longReply, op: undefined, status: undefined, activity: undefined },
    { kind: 'user', text: 'second question', op: undefined, status: undefined, activity: undefined },
    { kind: 'status', text: 'model unavailable', op: undefined, status: 'failed', activity: undefined },
    { kind: 'user', text: 'third question', op: undefined, status: undefined, activity: undefined },
    { kind: 'assistant', text: 'short answer', op: undefined, status: undefined, activity: undefined },
  ]);

  await sendTurn(codex, device, op2, 'stream it [long]', threads[0].id);
  assert.equal((await finished(device)).state, 'completed');
  for (const event of device.events) assertFits(event);
  assert.equal(device.text(), '长回复😀"\n'.repeat(1500));
  assert.ok(device.events.filter((event) => event.kind === 'delta').length > 5);

  const silent = phone();
  await sendTurn(codex, silent, op3, 'no deltas [nodelta]', threads[1].id);
  assert.equal((await finished(silent)).state, 'completed');
  assert.equal(silent.text(), 'Echo: no deltas [nodelta]');
});

test('text pieces never split a code point and respect the byte limit', () => {
  const text = '🙂'.repeat(900) + '\u0001'.repeat(500) + '中'.repeat(900);
  const pieces = splitText(text, 600);
  assert.equal(pieces.join(''), text);
  for (const piece of pieces) assert.ok(Buffer.byteLength(JSON.stringify(piece)) <= 600);
  assert.deepEqual(splitText(''), ['']);
  assert.deepEqual(historyPieces([{ id: 't', status: 'completed', items: [{ type: 'agentMessage', id: 'a', text: '' }] }]), []);
});
