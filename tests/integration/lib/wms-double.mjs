// The ITA's WMS test double (ADR-0035, T-074): a small WMS server on 127.0.0.1 for basemap-wms.
// It answers GetCapabilities in WMS 1.3.0 or 1.1.1 and GetMap with a PNG of one colour, the colour of
// the top-most layer asked for (the last in LAYERS), so a test can tell from the map's pixels which
// background is drawn and in which order its layers came. Every request is recorded with its
// parameters, names in upper case (WMS names ignore case).
//
// The layers (no projection on the root, so that each one's are its own and its parents'):
//   ita:land   "Land"   EPSG:3857, EPSG:4326
//   ita:roads  "Roads"  EPSG:3857
//   ita:polar  "Polar"  EPSG:3031, and EPSG:3413 from its parent layer "Polar group"
//
// `doctype`: none; 'bare', a DOCTYPE without an internal subset whose DTD address is this double's
// own /dtd/ path, as GeoServer's WMS 1.1.1 capabilities have (owner, EX), so that a test can check
// the DTD is never fetched; 'internal', a DOCTYPE with an internal subset and an entity, which the
// plugin must refuse. `refuseConnections()` closes the open connections and resets every new one
// while the port stays taken (a server that went away). Nothing is fetched from anywhere.
import { createServer } from 'node:http';
import { crc32, deflateSync } from 'node:zlib';
import { solidPng } from './fake-tiles.mjs';

/** The layers' colours (RGB), unlike the fake tiles', Natural Earth's and the symbols'. */
export const WMS_COLOURS = { 'ita:land': [150, 0, 200], 'ita:roads': [0, 150, 150], 'ita:polar': [240, 150, 0] };

/** The GetMap parameters the plugin's server part sends, each once (basemap-wms brief, function 2). */
export const GETMAP_PARAMETERS = ['SERVICE', 'VERSION', 'REQUEST', 'LAYERS', 'STYLES', 'FORMAT', 'TRANSPARENT', 'BBOX', 'WIDTH', 'HEIGHT'];

/**
 * A grey PNG of 8-pixel cells, each a grey from 40 to 215 drawn from `seed` (the same tile, the same picture): a picture
 * with something in it, for fmv, which takes a one-colour tile as no imagery (its README, "no imagery for the area"),
 * and a few kB a tile, so that a cache fills.
 */
function checkerPng(width, height, seed) {
  let state = seed >>> 0 || 1;
  const next = () => {
    state = (Math.imul(state, 1664525) + 1013904223) >>> 0;
    return state;
  };
  const columns = Math.ceil(width / 8);
  const cells = Array.from({ length: Math.ceil(height / 8) * columns }, () => 40 + (next() % 176));
  const rows = Buffer.alloc(height * (width + 1));
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) rows[y * (width + 1) + 1 + x] = cells[(y >> 3) * columns + (x >> 3)];
  }
  const chunk = (type, data) => {
    const body = Buffer.concat([Buffer.from(type, 'latin1'), data]);
    const out = Buffer.alloc(body.length + 8);
    out.writeUInt32BE(data.length, 0);
    body.copy(out, 4);
    out.writeUInt32BE(crc32(body), body.length + 4);
    return out;
  };
  const header = Buffer.alloc(13);
  header.writeUInt32BE(width, 0);
  header.writeUInt32BE(height, 4);
  header[8] = 8; // bit depth
  header[9] = 0; // grey
  return Buffer.concat([Buffer.from('89504e470d0a1a0a', 'hex'), chunk('IHDR', header), chunk('IDAT', deflateSync(rows)), chunk('IEND', Buffer.alloc(0))]);
}

/**
 * Starts a double on a free port. `version`: '1.3.0' (default) or '1.1.1'; `doctype` as above. `checker: true` answers
 * GetMap with grey cells in place of the layer's one colour (for fmv's WMS imagery).
 */
export function startWmsDouble({ version = '1.3.0', doctype = 'none', checker = false } = {}) {
  const requests = [];
  let refusing = false;
  const refused = { count: 0 };
  let base = '';
  const server = createServer((req, res) => {
    const url = new URL(req.url ?? '/', 'http://127.0.0.1');
    const params = new Map();
    const names = [];
    for (const [name, value] of url.searchParams) {
      names.push(name);
      params.set(name.toUpperCase(), value);
    }
    const request = { at: Date.now(), path: url.pathname, query: url.search, names, params };
    requests.push(request);
    if (url.pathname.startsWith('/dtd/')) {
      res.writeHead(404);
      res.end();
      return;
    }
    const kind = (params.get('REQUEST') ?? '').toLowerCase();
    if (kind === 'getcapabilities') {
      res.writeHead(200, { 'Content-Type': version === '1.3.0' ? 'text/xml' : 'application/vnd.ogc.wms_xml' });
      res.end(capabilities(version, doctype, base));
    } else if (kind === 'getmap') {
      const layers = (params.get('LAYERS') ?? '').split(',');
      const colour = WMS_COLOURS[layers.at(-1)];
      const width = Number(params.get('WIDTH'));
      const height = Number(params.get('HEIGHT'));
      if (colour === undefined || !(width >= 1 && width <= 4096 && height >= 1 && height <= 4096)) {
        res.writeHead(200, { 'Content-Type': 'application/vnd.ogc.se_xml' });
        res.end(`<?xml version="1.0"?><ServiceExceptionReport version="${version}"><ServiceException>bad request</ServiceException></ServiceExceptionReport>`);
        return;
      }
      res.writeHead(200, { 'Content-Type': 'image/png' });
      res.end(checker ? checkerPng(width, height, crc32(params.get('BBOX') ?? '')) : solidPng(width, height, colour));
    } else {
      res.writeHead(400, { 'Content-Type': 'text/plain' });
      res.end('unknown request');
    }
  });
  server.on('connection', (socket) => {
    if (refusing) {
      refused.count++;
      socket.resetAndDestroy();
    }
  });
  return new Promise((resolveStart) => {
    server.listen(0, '127.0.0.1', () => {
      base = `http://127.0.0.1:${server.address().port}`;
      resolveStart({
        /** The address for WMS requests, as an admin enters it. */
        url: `${base}/wms`,
        requests,
        /** The GetMap requests so far. */
        getMaps: () => requests.filter((r) => (r.params.get('REQUEST') ?? '').toLowerCase() === 'getmap'),
        /** The GetCapabilities requests so far. */
        capabilityReads: () => requests.filter((r) => (r.params.get('REQUEST') ?? '').toLowerCase() === 'getcapabilities'),
        /** Requests for the DTD (never expected). */
        dtdReads: () => requests.filter((r) => r.path.startsWith('/dtd/')),
        refuseConnections: () => {
          refusing = true;
          server.closeAllConnections(); // also the callers' open keep-alive connections
        },
        refused,
        close: () =>
          new Promise((resolveClose) => {
            server.closeAllConnections();
            server.close(() => resolveClose());
          }),
      });
    });
  });
}

function capabilities(version, doctype, base) {
  const v13 = version === '1.3.0';
  const crs = (codes) => codes.map((c) => (v13 ? `<CRS>${c}</CRS>` : `<SRS>${c}</SRS>`)).join('');
  const root = v13 ? 'WMS_Capabilities' : 'WMT_MS_Capabilities';
  const head =
    doctype === 'bare'
      ? `<!DOCTYPE ${root} SYSTEM "${base}/dtd/WMS_MS_Capabilities.dtd">\n`
      : doctype === 'internal'
        ? `<!DOCTYPE ${root} [<!ENTITY ita "Injected">]>\n`
        : '';
  const title = doctype === 'internal' ? '&ita;' : 'ITA WMS double';
  const online = `<OnlineResource xmlns:xlink="http://www.w3.org/1999/xlink" xlink:type="simple" xlink:href="${base}/wms"/>`;
  const dcp = `<DCPType><HTTP><Get>${online}</Get></HTTP></DCPType>`;
  return `<?xml version="1.0" encoding="UTF-8"?>
${head}<${root} version="${version}"${v13 ? ' xmlns="http://www.opengis.net/wms" xmlns:xlink="http://www.w3.org/1999/xlink"' : ''}>
  <Service><Name>${v13 ? 'WMS' : 'OGC:WMS'}</Name><Title>${title}</Title>${online}</Service>
  <Capability>
    <Request>
      <GetCapabilities><Format>${v13 ? 'text/xml' : 'application/vnd.ogc.wms_xml'}</Format>${dcp}</GetCapabilities>
      <GetMap><Format>image/png</Format><Format>image/jpeg</Format>${dcp}</GetMap>
    </Request>
    <Exception><Format>${v13 ? 'XML' : 'application/vnd.ogc.se_xml'}</Format></Exception>
    <Layer>
      <Title>ITA root</Title>
      <Layer queryable="0"><Name>ita:land</Name><Title>Land</Title>${crs(['EPSG:3857', 'EPSG:4326'])}</Layer>
      <Layer queryable="0"><Name>ita:roads</Name><Title>Roads</Title>${crs(['EPSG:3857'])}</Layer>
      <Layer>
        <Title>Polar group</Title>${crs(['EPSG:3413'])}
        <Layer queryable="0"><Name>ita:polar</Name><Title>Polar</Title>${crs(['EPSG:3031'])}</Layer>
      </Layer>
    </Layer>
  </Capability>
</${root}>
`;
}
