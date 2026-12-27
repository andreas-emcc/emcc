// A TCP relay of the test's own between a plugin's server part and a real WMS server (M12 T1: terrain and the ESA's
// GeoServer), so that a test can see the requests and make the server go away while the service itself keeps running
// (the ITA stops no service it did not start). Plain Node.js.
//   - `requests`: the request line of each HTTP request that passed (`GET /geoserver/ows?… HTTP/1.1`), in order;
//   - `cut()` closes the listener and every connection, as a server that stopped; `restore()` listens again on the
//     same port;
//   - `holdGetMap = true`: a GetMap request is taken and never passed on or answered (the connection stays open), as a
//     server that hangs on its maps while it still answers its capabilities.
import { createConnection, createServer } from 'node:net';

/** The request lines at the start of a chunk a client sent (an HTTP/1.1 GET has no body, so each starts a chunk or follows one). */
function requestLines(chunk) {
  return chunk
    .toString('latin1')
    .split('\r\n')
    .filter((line) => /^(GET|POST|HEAD) \S+ HTTP\/1\.[01]$/.test(line));
}

export async function startWmsRelay(host, port) {
  const sockets = new Set();
  const requests = [];
  let listener = null;
  let relayPort = 0;
  const state = { holdGetMap: false, held: 0 };
  const listen = () =>
    new Promise((resolve, reject) => {
      const server = createServer((inbound) => {
        const outbound = createConnection({ host, port });
        sockets.add(inbound);
        sockets.add(outbound);
        const end = () => {
          inbound.destroy();
          outbound.destroy();
          sockets.delete(inbound);
          sockets.delete(outbound);
        };
        inbound.on('error', end).on('close', end);
        outbound.on('error', end).on('close', end);
        inbound.on('data', (chunk) => {
          const lines = requestLines(chunk);
          requests.push(...lines);
          if (state.holdGetMap && lines.some((l) => /[?&]request=GetMap(&|\s|$)/i.test(l))) {
            state.held++;
            return; // taken, never passed on
          }
          outbound.write(chunk);
        });
        outbound.pipe(inbound);
      });
      server.once('error', reject);
      server.listen(relayPort, '127.0.0.1', () => {
        relayPort = server.address().port;
        listener = server;
        resolve();
      });
    });
  await listen();
  const cut = async () => {
    const server = listener;
    listener = null;
    for (const s of sockets) s.destroy();
    sockets.clear();
    if (server) await new Promise((resolve) => server.close(() => resolve()));
  };
  return {
    get port() {
      return relayPort;
    },
    requests,
    get holdGetMap() {
      return state.holdGetMap;
    },
    set holdGetMap(value) {
      state.holdGetMap = value;
    },
    /** How many GetMap requests were held. */
    get held() {
      return state.held;
    },
    cut,
    restore: async () => {
      if (listener === null) await listen();
    },
    close: cut,
  };
}
