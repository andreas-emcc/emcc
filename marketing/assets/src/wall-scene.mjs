// Sets up the fictional picture of fmv's wall of videos (wall.jpg; M12 or later, no login): the hostile
// column of tanks and trucks with a helicopter over it that uav-models-scene.mjs also uses, north of
// Sundsvall's harbour in the Simulation workspace, and four friendly UAVs with a simulated camera each:
// one on the lead tank, one on a truck, one on the helicopter and one on the harbour. Four fmv output
// links draw and send the videos, and four fmv input links on the same loopback ports receive them.
//
//   node wall-scene.mjs [base-url] [first-port]       (default http://127.0.0.1:18103 and 15611)
//
// The release must allow four encoders at once: emc2.conversions.max=4 in its settings/emcc.properties
// (the default is 2). It draws the videos from the imagery set in its settings folder: Lantmäteriet's
// historical orthophotos of 2001 (CC0), put there by hand (marketing/README.md). No height data is used,
// so the ground is flat at sea level. The models are those that come with emcc (CC0; the release's
// third-party notices). Names and positions are made up. Positions are WGS84, longitude first; speeds
// in m/s, heights in metres.
import { randomUUID } from "node:crypto";

const BASE = process.argv[2] ?? "http://127.0.0.1:18103";
const PORT = Number(process.argv[3] ?? 15611);
const LABEL = { policyIdentifier: { name: "NATO" }, classification: "UNCLASSIFIED" };
const SOURCE = { plugin: "marketing-scene" };
const FRIEND_UAV = "10030100001103000000";
const HOSTILE_TANK = "10061500001202000000";
const HOSTILE_TRUCK = "10061500001401000000";
const HOSTILE_HELICOPTER = "10060100001102000000";
const HARBOUR = [17.325, 62.392];
// The column's road, as in uav-models-scene.mjs, west to east.
const ROAD = [[17.31718, 62.39497], [17.32009, 62.395], [17.32396, 62.39505], [17.32784, 62.3951], [17.33171, 62.39513]];
const COLUMN_SPEED = 2.5;
const HELICOPTER_ALTITUDE = 30;
const MIDDLE = ROAD[Math.floor(ROAD.length / 2)];
// The UAVs: an orbit of `radius` km round `centre`, started at `start` quarters clockwise from the north.
const UAVS = [
  { name: "UAV 1", centre: MIDDLE, radius: 1.2, start: 1, altitude: 600, speed: 25, fov: 6, target: "T-1" },
  { name: "UAV 2", centre: MIDDLE, radius: 1.0, start: 3, altitude: 700, speed: 25, fov: 8, target: "L-1" },
  { name: "UAV 3", centre: HARBOUR, radius: 2.5, start: 2, altitude: 1800, speed: 40, fov: 28, target: null },
  { name: "UAV 4", centre: MIDDLE, radius: 1.1, start: 2, altitude: 500, speed: 25, fov: 5, target: "H-1" },
];
const orbit = ({ centre: [lon, lat], radius, start }) => {
  const quarters = [[0, 1], [1, 0], [0, -1], [-1, 0]];
  return [0, 1, 2, 3, 4].map((i) => {
    const [x, y] = quarters[(start + i) % 4];
    return [lon + (x * radius) / (111.32 * Math.cos((lat * Math.PI) / 180)), lat + (y * radius) / 111.32];
  });
};

async function call(method, path, body) {
  const r = await fetch(`${BASE}${path}`, { method, headers: body === undefined ? {} : { "Content-Type": "application/json" }, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await r.text();
  if (!r.ok) throw new Error(`${method} ${path}: ${r.status} ${text}`);
  return text === "" ? null : JSON.parse(text);
}
const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// fmv: for each UAV the output link that sends its camera's video, and the input link that receives it.
const settings = (await call("GET", "/api/settings/plugins/fmv")).values;
settings.links = UAVS.flatMap(({ name }, i) => [
  { name: `${name} out`, enabled: true, direction: "out", mode: "udp", address: "127.0.0.1", port: PORT + i },
  { name: `${name} video`, enabled: true, direction: "in", mode: "udp", port: PORT + i, cameraIdentity: "friend" },
]);
await call("PUT", "/api/settings/plugins/fmv", settings);
const links = (await call("GET", "/api/settings/plugins/fmv")).values.links;
const outputOf = (name) => `fmv/out-${links.find((l) => l.name === `${name} out`).id}`;

// The tracks and their routes, as change requests over the live picture WebSocket.
const socket = new WebSocket(`${BASE.replace(/^http/, "ws")}/api/live`);
const waiting = new Map();
let layers = null;
await new Promise((resolve, reject) => {
  socket.addEventListener("message", (e) => {
    const m = JSON.parse(String(e.data));
    if (m.type === "welcome") socket.send(JSON.stringify({ type: "subscribe", subscription: "layers", objects: false, workspaces: ["*"] }));
    if (m.layers && !layers) {
      layers = m.layers;
      resolve();
    }
    if (m.type === "change-outcome") waiting.get(m.requestId)?.(m);
  });
  socket.addEventListener("close", () => reject(new Error("connection closed")));
});
const sim = layers.find((l) => l.workspace === "simulator.simulation");
if (!sim) throw new Error("no Simulation layer in " + JSON.stringify(layers.map((l) => l.name)));
function create(data) {
  const requestId = randomUUID();
  const entityId = randomUUID();
  return new Promise((resolve, reject) => {
    waiting.set(requestId, (m) => (m.outcome === "applied" ? resolve(entityId) : reject(new Error(JSON.stringify(m.rejection ?? m)))));
    socket.send(JSON.stringify({ type: "change-request", request: { requestId, entityType: "object", operation: "create", entityId, data, source: SOURCE } }));
  });
}
const track = (sidc, name, [lon, lat], altitude) =>
  create({
    type: "core.symbol",
    dataType: "core.general",
    dataSource: "manual",
    layerId: sim.id,
    geometry: { type: "Point", coordinates: [lon, lat, altitude] },
    symbol: { standard: "APP-6D", sidc },
    properties: { name },
    label: LABEL,
  });
const route = (name, points, speed, altitude, end, colour) =>
  create({
    type: "core.shape",
    dataType: "simulator.route",
    dataSource: "manual",
    layerId: sim.id,
    geometry: { type: "LineString", coordinates: points },
    style: { strokeColor: colour, strokeWidth: 2, strokeDash: "dash", pointMarkers: "circle" },
    properties: { name },
    label: LABEL,
    extensions: { simulator: { points: points.map(() => ({ speedKind: "instant", speed, altitudeKind: "instant", altitude })), groups: [], end } },
  });
const putOn = (id, kind, objects, more = {}) => call("POST", "/api/plugins/simulator/put-on-route", { route: id, kind, objects, ...more });

// The tracks first, then the routes (a route created before its tracks would lose them).
const targets = {};
const column = [];
for (const [sidc, name] of [[HOSTILE_TANK, "T-1"], [HOSTILE_TANK, "T-2"], [HOSTILE_TRUCK, "L-1"], [HOSTILE_TRUCK, "L-2"], [HOSTILE_TANK, "T-3"]]) {
  column.push((targets[name] = await track(sidc, name, ROAD[0], 0)));
}
targets["H-1"] = await track(HOSTILE_HELICOPTER, "H-1", ROAD[0], HELICOPTER_ALTITUDE);
await putOn(await route("COLUMN", ROAD, COLUMN_SPEED, 0, "stop", "#d4382c"), "convoy", column, { spacing: 25 });
await putOn(await route("ESCORT", ROAD, COLUMN_SPEED, HELICOPTER_ALTITUDE, "stop", "#d4382c"), "single", [targets["H-1"]]);
for (const uav of UAVS) {
  const points = orbit(uav);
  uav.id = await track(FRIEND_UAV, uav.name, points[0], uav.altitude);
  await putOn(await route(`ORBIT ${uav.name.slice(4)}`, points, uav.speed, uav.altitude, "restart", "#1f78b4"), "single", [uav.id]);
}

// uav-simulation: a camera on each UAV, with the 3D models on. They start one at a time, each once the
// one before it is live: cameras that start together ask for more tiles of the imagery set than the
// server reads at once, and M12 leaves a refused tile grey. The tracks move once all four are live.
const live = async (name) => (await call("GET", "/api/plugins/fmv/streams")).some((s) => s.name === `${name} video` && s.state === "live");
for (let i = 0; ; i++) {
  const { outputs } = await call("GET", "/api/plugins/uav-simulation/cameras");
  if (UAVS.every(({ name }) => outputs.some((o) => o.id === outputOf(name)))) break;
  if (i === 30) throw new Error(`the outputs are not on offer: ${JSON.stringify(outputs)}`);
  await pause(1000);
}
for (const { name, id, target, fov } of UAVS) {
  const created = await call("POST", "/api/plugins/uav-simulation/cameras", {
    platform: id, horizontalFov: fov, frameSize: "1280x720", frameRate: 25, mission: "EMCC DEMO", output: outputOf(name), models: true, modelSoftness: 1,
    ...(target ? { mode: "trackObject", target: targets[target] } : { mode: "trackPoint", point: HARBOUR, pointHeight: 0 }),
  });
  await call("POST", `/api/plugins/uav-simulation/cameras/${created.id ?? created.camera?.id}/start`, {});
  // The first encoder start can fail while the photos load; the link starts it again after 60 s.
  for (let i = 0; !(await live(name)); i++) {
    if (i === 90) throw new Error(`${name} video is not live after 90 s`);
    await pause(1000);
  }
  console.log(`${name} video is live`);
}
await call("POST", "/api/plugins/simulator/routes/start", {});
await new Promise((resolve) => {
  socket.addEventListener("close", resolve);
  socket.close(1000);
});
console.log(`Four UAVs watch the column and the harbour; their videos go over 127.0.0.1:${PORT} to ${PORT + 3} to the links "UAV 1 video" to "UAV 4 video"`);
process.exit(0);
