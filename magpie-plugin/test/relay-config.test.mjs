import assert from 'node:assert/strict';
import { execFile, execFileSync, spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { createServer as createTlsServer } from 'node:https';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { macCompanion } from '../launch-agent.mjs';
import { encodePairing, localRelay, parsePairing, parseRelayUrl } from '../protocol.mjs';
import { dialRelay } from '../relay.mjs';
import { startFakeRelay } from './support/fake-relay.mjs';
import { until } from './support/lab.mjs';

const exec = promisify(execFile);

test('relayUrl defaults to USB and accepts only unambiguous Paseo WS/WSS endpoints', () => {
  assert.deepEqual(parseRelayUrl(), { endpoint: '127.0.0.1:18400', useTls: false });
  assert.deepEqual(parseRelayUrl('ws://127.0.0.1:18400/ws'), localRelay);
  assert.deepEqual(parseRelayUrl('ws://[::1]/ws'), { endpoint: '[::1]:80', useTls: false });
  assert.deepEqual(parseRelayUrl('wss://[2001:db8::1]:9443/ws'), { endpoint: '[2001:db8::1]:9443', useTls: true });
  for (const url of ['wss://relay.example', 'wss://relay.example/', 'wss://Relay.Example:443/ws']) {
    assert.deepEqual(parseRelayUrl(url), { endpoint: 'relay.example:443', useTls: true });
  }
  for (const url of [null, '', 443, 'https://relay.example/ws', 'ws://relay.example/ws', 'ws://localhost/ws',
    'ws://127.1/ws', 'wss://127.1/ws', 'wss://user:pass@relay.example/ws', 'wss://relay.example/ws?',
    'wss://relay.example/ws#', 'wss://relay.example/a/../ws', 'wss://relay.example/WS', 'wss://relay.example/ws/',
    'wss://relay.example\\ws', 'wss://relay.example:0/ws', 'wss://relay.example:65536/ws', 'wss://bad..example/ws',
    'wss://[2001:db8:::1]/ws', 'wss://relay.example/ws\n']) {
    assert.throws(() => parseRelayUrl(url), /Invalid relayUrl/);
  }
});

// Each page runs in its own sample Magpie directory; its control socket never belongs to launchd.
function fixture(t) {
  const root = realpathSync(mkdtempSync(join(tmpdir(), 'mp-page-')));
  const { socketPath } = macCompanion(root);
  mkdirSync(dirname(socketPath), { mode: 0o700 });
  t.after(() => {
    rmSync(dirname(socketPath), { recursive: true, force: true });
    rmSync(root, { recursive: true, force: true });
  });
  return { root, socketPath };
}

function runChild(t, args, cwd, env = {}) {
  const child = spawn(process.execPath, args, {
    cwd, stdio: ['ignore', 'ignore', 'ignore', 'ipc'], env: { PATH: process.env.PATH, TMPDIR: tmpdir(), ...env },
  });
  const exited = once(child, 'exit');
  t.after(async () => { child.kill(); await exited; });
  return child;
}

async function startPage(t, root, relayUrl) {
  const reserve = createServer();
  reserve.listen(0, '127.0.0.1');
  await once(reserve, 'listening');
  const port = reserve.address().port;
  await new Promise((resolve) => reserve.close(resolve));
  const entry = new URL('../index.mjs', import.meta.url).href;
  const page = runChild(t, ['--input-type=module', '-e',
    "const { PageService } = await import(process.argv[1]); await PageService({}, JSON.parse(process.argv[2])); process.send('ready');",
    entry, JSON.stringify({ port, relayUrl })], root);
  await once(page, 'message', { signal: AbortSignal.timeout(10000) });
  const url = 'http://127.0.0.1:' + port;
  const html = await (await fetch(url)).text();
  const token = html.match(/data-token="([a-f0-9]+)"/)[1];
  return async (action, params = {}) => (await fetch(url + '/control', {
    method: 'POST', body: JSON.stringify({ token, action, ...params }),
  })).json();
}

test('page accepts a legacy USB companion, blocks stale issuance and checks the returned offer', async (t) => {
  const { root, socketPath } = fixture(t);
  const wss = parseRelayUrl('wss://relay.example');
  const devices = [{ connected: true, allowUsage: false }];
  const codex = { enabled: false };
  let activeRelay;
  let offerRelay = localRelay;
  const issues = [];
  const legacy = createServer(async (req, res) => {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const message = JSON.parse(Buffer.concat(chunks));
    if (message.action === 'status') {
      res.end(JSON.stringify({ status: 'online', devices, codex, relay: activeRelay }));
    } else if (message.action === 'issue') {
      issues.push(message);
      const offer = { v: 2, serverId: 'fixture', daemonPublicKeyB64: Buffer.alloc(32).toString('base64'),
        relay: offerRelay, minimumSecurityMode: 'protected' };
      res.end(JSON.stringify({ link: encodePairing(offer, Buffer.alloc(32).toString('base64url')) }));
    } else {
      res.end(JSON.stringify({ error: 'unexpected_action' }));
    }
  });
  legacy.listen(socketPath);
  await once(legacy, 'listening');
  t.after(() => new Promise((resolve) => legacy.close(resolve)));

  const usb = await startPage(t, root);
  assert.equal((await usb('status')).status, 'online');
  const oldCode = await usb('issue');
  assert.deepEqual(parsePairing(oldCode.link).offer.relay, localRelay);
  assert.ok(oldCode.qr);

  const configured = await startPage(t, root, 'wss://relay.example/ws');
  assert.deepEqual(await configured('status'), { status: 'restart_required', devices, codex });
  assert.deepEqual(await configured('issue'), { error: 'restart_required' });
  const invalid = await startPage(t, root, 'ws://relay.example/ws');
  assert.deepEqual(await invalid('status'), { status: 'invalid_relay', canStop: true, devices, codex });
  assert.deepEqual(await invalid('start'), { error: 'invalid_relay' });
  assert.deepEqual(await invalid('issue'), { error: 'invalid_relay' });
  assert.equal(issues.length, 1);

  activeRelay = wss;
  assert.equal((await configured('status')).status, 'online');
  assert.deepEqual(await configured('issue'), { error: 'restart_required' });
  offerRelay = wss;
  const newCode = await configured('issue', { allowUsage: true });
  assert.deepEqual(parsePairing(newCode.link).offer.relay, wss);
  assert.ok(newCode.qr);
  assert.deepEqual(issues.at(-1), { action: 'issue', allowUsage: true, relay: wss });
});

test('a locally trusted WSS connection issues the same protected endpoint and reconnects', async (t) => {
  const { root, socketPath } = fixture(t);
  const cert = join(root, 'relay.pem');
  const key = join(root, 'relay.key');
  const config = join(root, 'openssl.cnf');
  writeFileSync(config, '[req]\nprompt=no\ndistinguished_name=dn\nx509_extensions=ext\n[dn]\nCN=loopback\n[ext]\nsubjectAltName=IP:127.0.0.1\nbasicConstraints=critical,CA:TRUE\n');
  execFileSync('openssl', ['req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '1',
    '-config', config, '-keyout', key, '-out', cert], { stdio: ['ignore', 'ignore', 'pipe'] });
  const relay = await startFakeRelay(createTlsServer({ cert: readFileSync(cert), key: readFileSync(key) }));
  t.after(() => relay.stop());
  const url = 'wss://' + relay.endpoint + '/ws';
  const expected = parseRelayUrl(url);
  const untrusted = dialRelay({ serverId: 'fixture', relay: expected }, 'server');
  const [error] = await once(untrusted, 'error');
  assert.equal(error.code, 'DEPTH_ZERO_SELF_SIGNED_CERT');

  // Only the test companion and reference client trust the disposable certificate.
  const trust = { NODE_EXTRA_CA_CERTS: cert };
  runChild(t, [fileURLToPath(new URL('../companion.mjs', import.meta.url)), join(root, 'connect-phone'), socketPath, url], root, trust);
  const control = await startPage(t, root, url);
  const status = await until(async () => {
    const status = await control('status');
    return status.status === 'online' && status;
  });
  assert.deepEqual(status.relay, expected);
  const { link, qr } = await control('issue');
  const { offer } = parsePairing(link);
  assert.deepEqual(offer.relay, expected);
  assert.equal(offer.minimumSecurityMode, 'protected');
  assert.ok(qr);

  const linkPath = join(root, 'offer');
  writeFileSync(linkPath, link, { mode: 0o600 });
  const client = fileURLToPath(new URL('../tools/test-client.mjs', import.meta.url));
  for (const args of [['pair', linkPath, 'Sample'], ['read']]) {
    const { stdout } = await exec(process.execPath, [client, join(root, 'phone.json'), ...args], {
      env: { PATH: process.env.PATH, ...trust }, timeout: 10000,
    });
    const reply = JSON.parse(stdout);
    assert.equal(reply.security, 'protected');
    assert.ok(reply.receipt);
  }
});
