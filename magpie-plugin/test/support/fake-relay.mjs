import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { WebSocketServer } from 'ws';

/**
 * Test stand-in for the Paseo v2 relay routes the plugin uses: one control
 * socket per server and one data socket per phone connection. It forwards
 * opaque frames, so the endpoints still run the real protected handshake.
 */
export async function startFakeRelay(server) {
  const wss = new WebSocketServer(server ? { server } : { host: '127.0.0.1', port: 0 });
  if (server) server.listen(0, '127.0.0.1');
  await once(wss, 'listening');
  const hosts = new Map();
  let dropHostFrames = false;

  const hostFor = (serverId) => {
    if (!hosts.has(serverId)) hosts.set(serverId, { control: null, links: new Map() });
    return hosts.get(serverId);
  };

  wss.on('connection', (socket, request) => {
    const url = new URL(request.url, 'http://relay');
    const host = hostFor(url.searchParams.get('serverId'));
    const role = url.searchParams.get('role');
    const connectionId = url.searchParams.get('connectionId');
    socket.on('error', () => {});

    if (role === 'server' && !connectionId) {
      host.control = socket;
      socket.send(JSON.stringify({ type: 'sync', connectionIds: [...host.links.keys()] }));
      socket.on('close', () => { if (host.control === socket) host.control = null; });
      return;
    }

    if (role === 'client') {
      const id = randomUUID();
      const link = { client: socket, server: null, backlog: [] };
      host.links.set(id, link);
      host.control?.send(JSON.stringify({ type: 'connected', connectionId: id }));
      socket.on('message', (data, isBinary) => {
        if (link.server) link.server.send(data, { binary: isBinary });
        else link.backlog.push([data, isBinary]);
      });
      socket.on('close', () => {
        host.links.delete(id);
        link.server?.close();
        host.control?.send(JSON.stringify({ type: 'disconnected', connectionId: id }));
      });
      return;
    }

    const link = host.links.get(connectionId);
    if (!link) { socket.close(); return; }
    link.server = socket;
    for (const [data, isBinary] of link.backlog.splice(0)) socket.send(data, { binary: isBinary });
    socket.on('message', (data, isBinary) => {
      if (!dropHostFrames && link.client.readyState === 1) link.client.send(data, { binary: isBinary });
    });
    socket.on('close', () => {
      link.client.close();
      wss.emit('hostPeerClose');
    });
  });

  return {
    endpoint: `127.0.0.1:${wss.address().port}`,
    waitForHostPeerClose: () => once(wss, 'hostPeerClose', { signal: AbortSignal.timeout(5000) }),
    /** Frames from the Mac stop reaching phones, as when a phone loses its network. */
    dropHostFrames(value) { dropHostFrames = value; },
    async stop() {
      for (const socket of wss.clients) socket.terminate();
      await new Promise((resolve) => wss.close(resolve));
      if (server) await new Promise((resolve) => server.close(resolve));
    },
  };
}
