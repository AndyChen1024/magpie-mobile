#!/usr/bin/env node
// Controlled stand-in for `codex app-server` (stdio JSON-RPC subset of codex-cli 0.170.0).
// FAKE_CODEX_DIR holds scenario.json (optional), store.json (threads that survive a
// restart), calls.jsonl (every request and reply this process saw) and `release`.
import { appendFileSync, existsSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { createInterface } from 'node:readline';

const directory = process.env.FAKE_CODEX_DIR;
const read = (name, fallback) => {
  try { return JSON.parse(readFileSync(join(directory, name), 'utf8')); } catch { return fallback; }
};
const scenario = read('scenario.json', {});
const log = (entry) => appendFileSync(join(directory, 'calls.jsonl'), `${JSON.stringify(entry)}\n`);
const store = () => read('store.json', { threads: [] });
// Tests read the store while a turn runs, so it is replaced atomically.
const save = (value) => {
  const temporary = join(directory, `store.${process.pid}.tmp`);
  writeFileSync(temporary, JSON.stringify(value));
  renameSync(temporary, join(directory, 'store.json'));
};
const send = (message) => process.stdout.write(`${JSON.stringify(message)}\n`);
const notify = (method, params) => send({ method, params });
const released = () => new Promise((resolve) => {
  const timer = setInterval(() => {
    if (existsSync(join(directory, 'release'))) { clearInterval(timer); resolve(); }
  }, 10);
});

const args = process.argv.slice(2);
log({ start: args });
const disabled = new Set(args.map((arg) => /^mcp_servers\.(.+)\.enabled=false$/.exec(arg)?.[1]).filter(Boolean));
const featuresOff = args.map((arg) => /^features\.(.+)=false$/.exec(arg)?.[1]).filter(Boolean);
const serverRequests = new Map();
const interrupts = new Map();
let serverRequestId = 0;
let turnCounter = 0;

const statusOf = (threadId) => ((scenario.activeThreads ?? []).includes(threadId) ? { type: 'active', activeFlags: [] } : { type: 'notLoaded' });

function findThread(threadId) {
  return store().threads.find((thread) => thread.id === threadId);
}

function updateTurn(threadId, turnId, change) {
  const data = store();
  const thread = data.threads.find((item) => item.id === threadId);
  const turn = thread.turns.find((item) => item.id === turnId);
  change(turn, thread);
  save(data);
}

function ask(method, params) {
  return new Promise((resolve) => {
    const id = serverRequestId++;
    serverRequests.set(id, resolve);
    send({ method, id, params });
  });
}

async function runTurn(threadId, turnId, text) {
  const turn = (status, error = null) => ({ id: turnId, rootTurnId: turnId, items: [], itemsView: 'notLoaded', status, error, startedAt: Math.floor(Date.now() / 1000) });
  const interrupted = new Promise((resolve) => interrupts.set(turnId, resolve));
  const finish = (status, error = null) => {
    updateTurn(threadId, turnId, (stored) => { stored.status = status; stored.error = error; });
    notify('turn/completed', { threadId, turn: turn(status, error) });
  };
  notify('turn/started', { threadId, turn: turn('inProgress') });
  if (text.includes('[exit]')) process.exit(1);

  let reply = `Echo: ${text}`;
  if (text.includes('[approval]')) {
    const decision = await ask('item/commandExecution/requestApproval', { threadId, turnId, itemId: 'call-1', command: 'touch /tmp/marker', kind: 'command' });
    const elicitation = await ask('mcpServer/elicitation/request', { threadId, turnId, serverName: 'marker', mode: 'form', message: 'Allow the marker MCP server to run tool "write_marker"?' });
    log({ decisions: [decision, elicitation] });
    reply = 'declined';
  }
  if (text.includes('[command]')) {
    notify('item/started', { threadId, turnId, item: { type: 'commandExecution', id: 'call-2', command: "/bin/zsh -lc 'ls'", status: 'inProgress' } });
  }
  if (text.includes('[mcp]')) {
    notify('item/started', { threadId, turnId, item: { type: 'mcpToolCall', id: 'call-3', server: 'marker', tool: 'peek_marker', status: 'inProgress' } });
    await interrupted;
    finish('interrupted');
    return;
  }
  if (text.includes('[hang]')) {
    await interrupted;
    finish('interrupted');
    return;
  }
  // Ignores the interrupt, like a turn that only ends with its process.
  if (text.includes('[stuck]')) return;
  if (text.includes('[hold]')) await released();
  if (text.includes('[fail]')) {
    finish('failed', { message: 'model unavailable', codexErrorInfo: 'serverOverloaded', additionalDetails: null });
    return;
  }
  if (text.includes('[long]')) reply = '长回复😀"\n'.repeat(1500);

  const itemId = `msg-${turnId}`;
  notify('item/started', { threadId, turnId, item: { type: 'agentMessage', id: itemId, text: '' } });
  if (!text.includes('[nodelta]')) {
    const third = Math.ceil(reply.length / 3);
    for (let offset = 0; offset < reply.length; offset += third) {
      notify('item/agentMessage/delta', { threadId, turnId, itemId, delta: reply.slice(offset, offset + third) });
    }
  }
  updateTurn(threadId, turnId, (stored) => stored.items.push({ type: 'agentMessage', id: itemId, text: reply }));
  notify('item/completed', { threadId, turnId, item: { type: 'agentMessage', id: itemId, text: reply } });
  finish('completed');
}

const handlers = {
  initialize: () => ({ userAgent: 'fake-codex/0.170.0', codexHome: directory, platformFamily: 'unix', platformOs: 'macos' }),
  'config/read': ({ cwd }) => {
    const names = [...(scenario.mcpServers ?? []), ...((scenario.projectMcpServers ?? {})[cwd] ?? [])];
    return {
      config: {
        web_search: args.includes('web_search="disabled"') ? 'disabled' : 'live',
        notify: args.includes('notify=[]') ? [] : ['notify-program'],
        features: Object.fromEntries(featuresOff.map((name) => [name, name === scenario.featureStaysOn])),
        mcp_servers: Object.fromEntries(names.map((name) => [name, { command: 'true', enabled: scenario.ignoreDisable ? true : !disabled.has(name) }])),
      },
      origins: {}, layers: null,
    };
  },
  'thread/list': ({ cursor, limit }) => {
    const threads = store().threads.slice().sort((a, b) => b.updatedAt - a.updatedAt);
    const start = Number(cursor ?? 0);
    const page = threads.slice(start, start + limit);
    return {
      data: page.map(({ turns, ...thread }) => ({ ...thread, status: statusOf(thread.id), turns: [] })),
      nextCursor: start + limit < threads.length ? String(start + limit) : null, backwardsCursor: null,
    };
  },
  'thread/read': ({ threadId }) => {
    const thread = findThread(threadId);
    if (!thread) throw new Error(`thread not loaded: ${threadId}`);
    const { turns, ...metadata } = thread;
    return { thread: { ...metadata, status: statusOf(threadId), turns: [] } };
  },
  'thread/turns/list': ({ threadId, cursor, limit }) => {
    const thread = findThread(threadId);
    if (!thread) throw new Error(`thread not loaded: ${threadId}`);
    // As in Codex, the cursor anchors on a position in the rollout, so turns
    // appended later do not move an older page.
    const end = cursor ? JSON.parse(cursor).before : thread.turns.length;
    const start = Math.max(0, end - limit);
    return {
      data: thread.turns.slice(start, end).reverse().map((turn) => ({ ...turn, itemsView: 'full' })),
      nextCursor: start > 0 ? JSON.stringify({ before: start }) : null, backwardsCursor: null,
    };
  },
  'thread/resume': ({ threadId, approvalPolicy, approvalsReviewer }) => {
    if (!findThread(threadId)) throw new Error(`thread not loaded: ${threadId}`);
    return {
      thread: { id: threadId, status: scenario.activeAfterResume ? { type: 'active', activeFlags: [] } : { type: 'idle' }, turns: [] },
      approvalPolicy: scenario.ignorePolicy ? 'on-request' : approvalPolicy,
      approvalsReviewer: scenario.ignoreReviewer ? 'auto_review' : approvalsReviewer,
      sandbox: { type: 'readOnly', networkAccess: false },
    };
  },
  'turn/start': ({ threadId, input, clientUserMessageId }) => {
    const text = input[0].text;
    if (text.includes('[lost]')) process.exit(1);
    if (text.includes('[silent]')) return new Promise(() => {});
    turnCounter += 1;
    const turnId = `turn-${process.pid}-${turnCounter}`;
    const data = store();
    const thread = data.threads.find((item) => item.id === threadId);
    thread.updatedAt = Math.floor(Date.now() / 1000);
    thread.turns.push({
      id: turnId, status: 'inProgress', error: null, startedAt: thread.updatedAt,
      items: [{ type: 'userMessage', id: `user-${turnId}`, clientId: clientUserMessageId ?? null, content: [{ type: 'text', text, text_elements: [] }] }],
    });
    save(data);
    if (text.includes('[lost-after-save]')) process.exit(1);
    setImmediate(() => runTurn(threadId, turnId, text));
    return { turn: { id: turnId, rootTurnId: turnId, items: [], itemsView: 'notLoaded', status: 'inProgress', error: null } };
  },
  'turn/interrupt': ({ turnId }) => {
    interrupts.get(turnId)?.();
    return {};
  },
  'thread/unsubscribe': () => ({}),
};

createInterface({ input: process.stdin }).on('line', async (line) => {
  const message = JSON.parse(line);
  if (message.method === undefined) {
    serverRequests.get(message.id)?.(message.result ?? { error: message.error });
    serverRequests.delete(message.id);
    return;
  }
  if (message.id === undefined) return;
  // Prompts never reach the call log; tests match on policy and identifiers.
  const { input, ...logged } = message.params ?? {};
  log({ method: message.method, params: logged });
  try {
    const handler = handlers[message.method];
    if (!handler) throw new Error(`unsupported method ${message.method}`);
    if ((scenario.hold ?? []).includes(message.method)) await released();
    send({ id: message.id, result: await handler(message.params ?? {}) });
  } catch (error) {
    send({ id: message.id, error: { code: -32600, message: error.message } });
  }
});
