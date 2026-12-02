import { createPrivateKey, generateKeyPairSync, randomUUID, sign } from 'node:crypto';
import { mkdirSync, readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { openClientSecureChannel } from '@getpaseo/relay/e2ee';
import { writePrivateJson } from '../host.mjs';
import { dialRelay, secureTransport } from '../relay.mjs';
import { parsePairing, proofBytes, version } from '../protocol.mjs';

export async function openPhone(identity) {
  const socket = dialRelay(identity.offer, 'client');
  const transport = secureTransport(socket);
  const pending = new Map();
  const listeners = new Set();
  let channel;
  let nonce;
  let ready;
  let failed;

  function closePending() {
    failed(new Error('Protected connection unavailable'));
    for (const pendingRequest of pending.values()) pendingRequest.reject(new Error('Connection closed'));
    pending.clear();
  }

  const initial = new Promise((resolve, reject) => { ready = resolve; failed = reject; });
  const timeout = setTimeout(() => socket.terminate(), 12000);
  socket.on('close', closePending);
  socket.once('open', () => {
    openClientSecureChannel(transport, {
      daemonPublicKeyB64: identity.offer.daemonPublicKeyB64,
      minimumMode: 'protected',
      events: {
        onmessage(raw) {
          const reply = JSON.parse(raw);
          if (reply.v !== version) return;
          if (reply.type === 'challenge' && reply.serverId === identity.offer.serverId) {
            nonce = reply.nonce;
            ready();
          }
          if (reply.type === 'result') pending.get(reply.id)?.resolve(reply);
          if (reply.type === 'event') for (const listener of listeners) listener(reply);
        },
        onerror: () => socket.terminate(),
      },
    }).then((secureChannel) => { channel = secureChannel; }).catch(() => socket.terminate());
  });
  try {
    await initial;
  } finally {
    clearTimeout(timeout);
  }

  async function request(type, fields = {}) {
    const id = randomUUID();
    let timer;
    if (socket.readyState !== 1) throw new Error('Connection closed');
    try {
      const response = new Promise((resolve, reject) => {
        pending.set(id, { resolve, reject });
        timer = setTimeout(() => reject(new Error('Request timed out')), 8000);
      });
      try {
        await channel.send(JSON.stringify({ v: version, type, id, ...fields }));
      } catch {
        socket.terminate();
      }
      return await response;
    } finally {
      clearTimeout(timer);
      pending.delete(id);
    }
  }

  function authorize(operation, { ticket, label } = {}) {
    const publicKey = identity.key.x;
    const key = createPrivateKey({ key: identity.key, format: 'jwk' });
    const proof = proofBytes(identity.offer.serverId, nonce, operation, publicKey, ticket);
    return request(operation, {
      publicKey, signature: sign(null, proof, key).toString('base64url'), ticket, label,
    });
  }

  return {
    securityMode: channel.securityMode(),
    request,
    onEvent(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    pair: (ticket, label) => authorize('device.pair', { ticket, label }),
    authenticate: () => authorize('device.auth'),
    close: () => socket.close(),
  };
}

export function readIdentity(path) { return JSON.parse(readFileSync(path, 'utf8')); }

export function identityFor(path, offer) {
  try {
    const identity = readIdentity(path);
    if (identity.offer.serverId !== offer.serverId ||
        identity.offer.daemonPublicKeyB64 !== offer.daemonPublicKeyB64) throw new Error('Identity belongs to another Mac');
    return identity;
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
    const identity = { offer, key: generateKeyPairSync('ed25519').privateKey.export({ format: 'jwk' }) };
    mkdirSync(dirname(path), { recursive: true, mode: 0o700 });
    writePrivateJson(path, identity);
    return identity;
  }
}

const usage = `Usage: node tools/test-client.mjs IDENTITY COMMAND
  pair LINK_FILE LABEL
  read [--show-name]
  codex-status
  codex-list [--show-text]
  codex-read THREAD_ID [--show-text]
  codex-send THREAD_ID PROMPT_FILE [--operation ID] [--show-text]
  codex-get OPERATION_ID [--show-text]`;

/** Follows one operation until it ends. Prompt and reply text stay out of the output unless asked for. */
async function followTurn(phone, start, showText) {
  let finish;
  const finished = new Promise((resolve) => { finish = resolve; });
  const terminal = (state) => ['completed', 'failed', 'interrupted'].includes(state);
  const stop = phone.onEvent((event) => {
    if (event.event !== 'codex.turn') return;
    const { v, type, event: name, text, ...summary } = event;
    console.log(JSON.stringify(showText ? { ...summary, text } : { ...summary, ...(text === undefined ? {} : { textBytes: Buffer.byteLength(text) }) }));
    if (event.kind === 'state' && terminal(event.state)) finish();
  });
  const timer = setTimeout(finish, 20 * 60 * 1000);
  try {
    const reply = await start();
    const { v, type, id, ...result } = reply;
    console.log(JSON.stringify(result));
    if (reply.error) process.exitCode = 1;
    else if (!terminal(reply.state)) await finished;
    if (reply.replay === 'unavailable') {
      // The Mac no longer has this turn's stream. The session history is the record.
      const history = await readHistory(phone, reply.threadId);
      const sent = history.findIndex((entry) => entry.kind === 'user' && entry.op === reply.operationId);
      console.log(JSON.stringify({
        reconciledFromHistory: true, delivered: sent !== -1,
        ...(sent === -1 ? {} : { following: history.slice(sent + 1).map(({ kind, text }) => (showText ? { kind, text } : { kind, textBytes: Buffer.byteLength(text) })) }),
      }));
    }
  } finally {
    clearTimeout(timer);
    stop();
  }
}

/** Pages arrive newest first and long messages tail first; returns entries oldest first. */
async function readHistory(phone, threadId) {
  const pieces = [];
  let cursor;
  do {
    const page = await phone.request('codex.session.read', { threadId, ...(cursor ? { cursor } : {}) });
    if (page.error) throw new Error(page.error);
    pieces.push(...page.entries);
    cursor = page.nextCursor;
  } while (cursor);
  const entries = [];
  for (const piece of pieces.reverse()) {
    const last = entries.at(-1);
    if (last && last.id === piece.id && last.turn === piece.turn) last.text += piece.text;
    else entries.push({ ...piece });
  }
  return entries;
}

async function runCodex(phone, command, args) {
  const showText = args.includes('--show-text');
  const [first, second] = args.filter((arg) => !arg.startsWith('--'));
  const print = (reply) => {
    const { v, type, id, ...result } = reply;
    console.log(JSON.stringify(result));
    if (reply.error) process.exitCode = 1;
  };
  switch (command) {
    case 'codex-status':
      print(await phone.request('codex.status'));
      break;
    case 'codex-list': {
      let cursor;
      do {
        const page = await phone.request('codex.sessions.list', cursor ? { cursor } : {});
        if (page.error) { print(page); return; }
        for (const session of page.sessions) {
          console.log(JSON.stringify(showText ? session : { id: session.id, updatedAt: session.updatedAt, busy: session.busy }));
        }
        cursor = page.nextCursor;
      } while (cursor);
      break;
    }
    case 'codex-read': {
      let entries;
      try {
        entries = await readHistory(phone, first);
      } catch (error) {
        print({ error: error.message });
        return;
      }
      for (const { part, parts, text, ...entry } of entries) {
        console.log(JSON.stringify(showText ? { ...entry, text } : { ...entry, textBytes: Buffer.byteLength(text) }));
      }
      break;
    }
    case 'codex-send': {
      const text = readFileSync(second, 'utf8').trim();
      const flag = args.indexOf('--operation');
      const operationId = flag === -1 ? randomUUID() : args[flag + 1];
      await followTurn(phone, () => phone.request('codex.turn.send', { operationId, threadId: first, text }), showText);
      break;
    }
    case 'codex-get':
      await followTurn(phone, () => phone.request('codex.turn.get', { operationId: first }), showText);
      break;
    default:
  }
}

async function run() {
  const [profile, command, linkPath, label] = process.argv.slice(2);
  const codexCommands = ['codex-status', 'codex-list', 'codex-read', 'codex-send', 'codex-get'];
  const needsArgument = { 'codex-read': 1, 'codex-send': 2, 'codex-get': 1 }[command] ?? 0;
  if (!profile || !['pair', 'read', ...codexCommands].includes(command) || (command === 'pair' && (!linkPath || !label)) ||
      process.argv.slice(4).filter((arg) => !arg.startsWith('--')).length < needsArgument) {
    console.error(usage);
    process.exitCode = 2;
    return;
  }
  const pairing = command === 'pair' ? parsePairing(readFileSync(linkPath, 'utf8')) : null;
  const identity = pairing ? identityFor(profile, pairing.offer) : readIdentity(profile);
  const phone = await openPhone(identity);
  try {
    const auth = pairing ? await phone.pair(pairing.ticket, label) : await phone.authenticate();
    if (codexCommands.includes(command)) {
      if (auth.error) {
        console.log(JSON.stringify({ authorization: auth.error }));
        process.exitCode = 1;
      } else {
        await runCodex(phone, command, process.argv.slice(4));
      }
      return;
    }
    const reply = await phone.request('host.get');
    const safe = { security: phone.securityMode, id: reply.id };
    if (reply.error) {
      console.log(JSON.stringify({ ...safe, authorization: auth.error ?? 'ok', error: reply.error }));
      process.exitCode = 1;
    } else {
      console.log(JSON.stringify({ ...safe, receipt: reply.receipt, displayNameReceived: Boolean(reply.displayName),
        ...(linkPath === '--show-name' ? { displayName: reply.displayName } : {}) }));
    }
  } finally {
    phone.close();
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  run().catch(() => {
    console.error('Could not complete the reference client operation.');
    process.exitCode = 1;
  });
}
