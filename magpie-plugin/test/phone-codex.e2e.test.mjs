import assert from 'node:assert/strict';
import { generateKeyPairSync, randomUUID } from 'node:crypto';
import { mkdirSync, readFileSync } from 'node:fs';
import { request } from 'node:http';
import { join } from 'node:path';
import { test } from 'node:test';
import { startHost } from '../host.mjs';
import { parsePairing } from '../protocol.mjs';
import { openPhone } from '../tools/test-client.mjs';
import { startFakeRelay } from './support/fake-relay.mjs';
import { assembleHistory, createLab, thread, threadA, threadB, until } from './support/lab.mjs';

function control(socketPath, body) {
  return new Promise((resolve, reject) => {
    const payload = JSON.stringify(body);
    const req = request({ socketPath, path: '/', method: 'POST', headers: { 'Content-Length': Buffer.byteLength(payload) } }, (res) => {
      let content = '';
      res.on('data', (chunk) => { content += chunk; });
      res.on('end', () => resolve(JSON.parse(content)));
    });
    req.on('error', reject);
    req.end(payload);
  });
}

const newIdentity = (offer) => ({ offer, key: generateKeyPairSync('ed25519').privateKey.export({ format: 'jwk' }) });

/** The reference phone, the real host and the real protected channel over a stand-in relay. */
async function startStack(t, threads, scenario) {
  const lab = createLab(t, { threads, scenario });
  const relay = await startFakeRelay();
  mkdirSync(join(lab.root, 's'), { mode: 0o700 });
  const socketPath = join(lab.root, 's', 'c.sock');
  const options = { relay: { endpoint: relay.endpoint, useTls: false }, codex: { env: lab.env, limits: { deltaFlushMs: 5 } } };
  let host = startHost(lab.state, socketPath, options);
  const phones = [];
  lab.onCleanup(async () => {
    for (const phone of phones) phone.close();
    host.stop();
    await relay.stop();
  });
  const call = (action, extra = {}) => control(socketPath, { action, ...extra });
  await until(async () => (await call('status').catch(() => ({}))).status === 'online');
  return {
    lab, relay, call,
    async connect(identity) {
      const phone = await openPhone(identity);
      phones.push(phone);
      return phone;
    },
    async pair(label) {
      const pairing = parsePairing((await call('issue')).link);
      const identity = newIdentity(pairing.offer);
      const phone = await this.connect(identity);
      const reply = await phone.pair(pairing.ticket, label);
      assert.equal(reply.error, undefined);
      return { identity, phone, deviceId: reply.deviceId };
    },
    async restartHost() {
      host.stop();
      await new Promise((resolve) => setTimeout(resolve, 100));
      host = startHost(lab.state, socketPath, options);
      await until(async () => (await call('status').catch(() => ({}))).status === 'online');
    },
  };
}

function collect(phone) {
  const events = [];
  phone.onEvent((event) => events.push(event));
  return {
    events,
    state: () => events.filter((event) => event.kind === 'state').at(-1)?.state,
    text: () => events.filter((event) => event.kind === 'delta').map((event) => event.text).join(''),
  };
}

test('Codex is reachable only for paired devices, and only after it is enabled on the Mac', async (t) => {
  const stack = await startStack(t, [thread(threadA, { name: 'Original session', turns: [
    { id: 'turn-1', status: 'completed', error: null, startedAt: 1, items: [
      { type: 'userMessage', id: 'u1', clientId: null, content: [{ type: 'text', text: 'first question' }] },
      { type: 'agentMessage', id: 'a1', text: 'first answer' },
    ] },
  ] })]);
  const { phone, identity, deviceId } = await stack.pair('Test phone A');

  assert.equal((await phone.request('codex.status')).enabled, false);
  assert.equal((await phone.request('codex.sessions.list')).error, 'codex_disabled');
  assert.equal((await phone.request('codex.turn.send', { operationId: randomUUID(), threadId: threadA, text: 'hello' })).error, 'codex_disabled');
  assert.equal((await stack.call('status')).codex.enabled, false);

  const enabled = await stack.call('codex.enable');
  assert.equal(enabled.codex.enabled, true);
  assert.equal((await stack.call('codex.enable', { bin: '/nonexistent/codex' })).error, 'invalid_codex_bin');
  assert.deepEqual(await phone.request('codex.status').then(({ enabled: on, readOnly, approvals }) => ({ on, readOnly, approvals })), {
    on: true, readOnly: true, approvals: 'declined',
  });

  const stranger = await stack.connect(newIdentity(identity.offer));
  assert.equal((await stranger.request('codex.sessions.list')).error, 'device_not_authorized');
  assert.equal((await stranger.authenticate()).error, 'device_not_authorized');
  assert.equal((await stranger.request('codex.turn.send', { operationId: randomUUID(), threadId: threadA, text: 'hello' })).error, 'device_not_authorized');

  const listed = await phone.request('codex.sessions.list');
  assert.deepEqual(listed.sessions.map(({ id, title, busy }) => ({ id, title, busy })), [{ id: threadA, title: 'Original session', busy: false }]);
  const history = await phone.request('codex.session.read', { threadId: threadA });
  assert.deepEqual(assembleHistory(history.entries).map(({ kind, text }) => [kind, text]), [['user', 'first question'], ['assistant', 'first answer']]);

  const stream = collect(phone);
  const operationId = randomUUID();
  const accepted = await phone.request('codex.turn.send', { operationId, threadId: threadA, text: 'follow-up' });
  assert.deepEqual({ state: accepted.state, duplicate: accepted.duplicate }, { state: 'accepted', duplicate: false });
  await until(() => stream.state() === 'completed');
  assert.equal(stream.text(), 'Echo: follow-up');
  const after = await phone.request('codex.session.read', { threadId: threadA });
  assert.deepEqual(assembleHistory(after.entries).slice(-2).map(({ kind, text, op }) => [kind, text, op]), [
    ['user', 'follow-up', operationId], ['assistant', 'Echo: follow-up', undefined],
  ]);

  // Another paired phone cannot see or adopt this phone's operation.
  const other = await stack.pair('Test phone B');
  assert.equal((await other.phone.request('codex.turn.get', { operationId })).error, 'unknown_operation');
  assert.equal((await other.phone.request('codex.turn.send', { operationId, threadId: threadA, text: 'follow-up' })).error, 'operation_conflict');

  // Revoking on the Mac cuts off the open connection and its event stream.
  const held = randomUUID();
  await phone.request('codex.turn.send', { operationId: held, threadId: threadA, text: 'second [hold]' });
  await until(() => stream.events.some((event) => event.operationId === held && event.state === 'running'));
  const seen = stream.events.length;
  await stack.call('revoke', { id: deviceId });
  stack.lab.release();
  await until(() => stack.lab.stored(threadA).turns.at(-1).status === 'completed');
  await new Promise((resolve) => setTimeout(resolve, 100));
  assert.equal(stream.events.length, seen);
  assert.equal((await phone.request('codex.sessions.list')).error, 'device_not_authorized');
  assert.equal((await phone.request('codex.turn.get', { operationId: held })).error, 'device_not_authorized');
  assert.equal(stack.lab.count('turn/start'), 2);

  const ledger = JSON.parse(readFileSync(join(stack.lab.state, 'codex-operations.json'), 'utf8'));
  assert.ok(!JSON.stringify(ledger).includes('follow-up'), 'the ledger stores a digest, never the prompt');
});

test('a send whose reply is lost is resolved after reconnecting, without a second turn', async (t) => {
  const stack = await startStack(t, [thread(threadA), thread(threadB)]);
  await stack.call('codex.enable');
  const { phone, identity } = await stack.pair('Test phone');
  const operationId = randomUUID();
  const payload = { operationId, threadId: threadA, text: 'did this arrive? [hold]' };

  // The Mac receives and starts the turn, but nothing gets back to the phone.
  stack.relay.dropHostFrames(true);
  const unanswered = phone.request('codex.turn.send', payload).then(() => 'answered', () => 'connection lost');
  await until(() => stack.lab.count('turn/start') === 1);
  phone.close();
  assert.equal(await unanswered, 'connection lost');
  stack.relay.dropHostFrames(false);

  const second = await stack.connect(identity);
  assert.equal((await second.authenticate()).error, undefined);
  const stream = collect(second);
  const status = await second.request('codex.turn.get', { operationId, afterSeq: 0 });
  assert.equal(status.state, 'running');
  stack.lab.release();
  await until(() => stream.state() === 'completed');
  assert.equal(stream.text(), 'Echo: did this arrive? [hold]');
  assert.deepEqual(stream.events.map((event) => event.seq), stream.events.map((_, index) => index + 1));

  // An explicit retry with the same operationId is answered from the record.
  const retried = await second.request('codex.turn.send', payload);
  assert.deepEqual({ state: retried.state, duplicate: retried.duplicate }, { state: 'completed', duplicate: true });

  // A send that never reached the Mac is unknown there, and can be sent once.
  const neverSent = randomUUID();
  assert.equal((await second.request('codex.turn.get', { operationId: neverSent })).error, 'unknown_operation');
  assert.equal((await second.request('codex.turn.send', { operationId: neverSent, threadId: threadB, text: 'now sent' })).duplicate, false);
  await until(() => stream.events.some((event) => event.operationId === neverSent && event.state === 'completed'));

  // The record survives a restart of the Mac service. The stream does not, so the
  // phone is told to rebuild the turn from the session history, and does.
  const lastSeen = stream.events.at(-1);
  await stack.restartHost();
  const third = await stack.connect(identity);
  assert.equal((await third.authenticate()).error, undefined);
  const afterRestart = collect(third);
  for (const [id, body] of [[operationId, payload], [neverSent, { operationId: neverSent, threadId: threadB, text: 'now sent' }]]) {
    const known = await third.request('codex.turn.get', { operationId: id, afterSeq: lastSeen.seq, epoch: lastSeen.epoch });
    assert.deepEqual({ state: known.state, replay: known.replay, lastSeq: known.lastSeq }, { state: 'completed', replay: 'unavailable', lastSeq: 0 });
    assert.notEqual(known.epoch, lastSeen.epoch);
    const history = assembleHistory((await third.request('codex.session.read', { threadId: body.threadId })).entries);
    const delivered = history.findIndex((entry) => entry.kind === 'user' && entry.op === id);
    assert.deepEqual([history[delivered].text, history[delivered + 1].text], [body.text, `Echo: ${body.text}`]);
    assert.equal((await third.request('codex.turn.send', body)).duplicate, true);
  }
  assert.deepEqual(afterRestart.events, []);
  assert.equal(stack.lab.count('turn/start'), 2);
});

test('a grant revoked while Codex is still answering gets no session data', async (t) => {
  const stack = await startStack(t, [thread(threadA, { name: 'Private title', turns: [
    { id: 'turn-1', status: 'completed', error: null, startedAt: 1, items: [
      { type: 'userMessage', id: 'u1', clientId: null, content: [{ type: 'text', text: 'private question' }] },
    ] },
  ] })], { hold: ['thread/turns/list', 'thread/list'] });
  await stack.call('codex.enable');
  const { phone, deviceId } = await stack.pair('Test phone');

  const pendingRead = phone.request('codex.session.read', { threadId: threadA });
  const pendingList = phone.request('codex.sessions.list');
  await until(() => stack.lab.count('thread/turns/list') === 1 && stack.lab.count('thread/list') === 1);
  await stack.call('revoke', { id: deviceId });
  stack.lab.release();

  for (const reply of await Promise.all([pendingRead, pendingList])) {
    assert.equal(reply.error, 'device_not_authorized');
    assert.ok(!('entries' in reply) && !('sessions' in reply));
    assert.ok(!JSON.stringify(reply).includes('rivate'));
  }
});
