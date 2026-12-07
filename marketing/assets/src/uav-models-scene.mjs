// Sets up the fictional picture of the simulated camera's 3D models (uav-models.jpg; M10 or later, no
// login): a hostile column of tanks and trucks with a helicopter over it, moving along Sundsvall's harbour
// in the Simulation workspace, and a friendly UAV that circles the column with a simulated camera
// (uav-simulation) that tracks the lead tank, with "Show the simulated tracks as 3D models" on. An fmv
// output link draws and sends the video, and an fmv input link on the same loopback port receives it, so
// that View shows the camera, its field of view and the video.
//
//   node uav-models-scene.mjs [base-url] [port]       (default http://127.0.0.1:18103 and 15610)
//
// The release draws the video from the imagery set in its settings folder: Lantmäteriet's historical
// orthophotos of 2001 (CC0), put there by hand (marketing/README.md). No height data is used, so the
// ground is flat at sea level, as the manual says for a camera without DTED. The models are the four
// that come with emcc (CC0; the release's third-party notices). Names and positions are made up.
// Positions are WGS84, longitude first; speeds in m/s, heights in metres.
import { randomUUID } from "node:crypto";

const BASE = process.argv[2] ?? "http://127.0.0.1:18103";
const PORT = Number(process.argv[3] ?? 15610);
const LABEL = { policyIdentifier: { name: "NATO" }, classification: "UNCLASSIFIED" };
const SOURCE = { plugin: "marketing-scene" };
// APP-6D codes; their entity picks the model (the SDK's ModelTable).
const FRIEND_UAV = "10030100001103000000";
const HOSTILE_TANK = "10061500001202000000"; // land equipment, tank: the tank model
const HOSTILE_TRUCK = "10061500001401000000"; // land equipment, utility vehicle: the truck model
const HOSTILE_HELICOPTER = "10060100001102000000"; // air, military rotary wing: the helicopter model
// The column's road, the eastbound carriageway north of the harbour's warehouses as the 2001
// orthophotos show it, west to east; and the UAV's orbit round its middle.
const ROAD = (process.env.ROAD ?? "17.31718,62.39497;17.32009,62.39500;17.32396,62.39505;17.32784,62.39510;17.33171,62.39513")
  .split(";").map((p) => p.split(",").map(Number));
const CENTRE = ROAD[Math.floor(ROAD.length / 2)];
const R_LON = 0.024; // about 1.2 km east-west at 62.4 N
const R_LAT = 0.011; // about 1.2 km north-south
const ORBIT = [[0, 1], [1, 0], [0, -1], [-1, 0], [0, 1]].map(([x, y]) => [CENTRE[0] + x * R_LON, CENTRE[1] + y * R_LAT]);
const UAV_ALTITUDE = 600;
const UAV_SPEED = 40;
const COLUMN_SPEED = 2.5; // slow, so that the column is still on the straight when the picture is taken
const HELICOPTER_ALTITUDE = 30;
const FOV = Number(process.env.FOV ?? 6);

async function call(method, path, body) {
  const r = await fetch(`${BASE}${path}`, { method, headers: body === undefined ? {} : { "Content-Type": "application/json" }, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await r.text();
  if (!r.ok) throw new Error(`${method} ${path}: ${r.status} ${text}`);
  return text === "" ? null : JSON.parse(text);
}
const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// fmv: the output link that sends the camera's video, and the input link that receives it.
const settings = (await call("GET", "/api/settings/plugins/fmv")).values;
settings.links = [
  { name: "UAV out", enabled: true, direction: "out", mode: "udp", address: "127.0.0.1", port: PORT },
  { name: "UAV 2 video", enabled: true, direction: "in", mode: "udp", port: PORT, cameraIdentity: "friend" },
];
await call("PUT", "/api/settings/plugins/fmv", settings);
const outLink = (await call("GET", "/api/settings/plugins/fmv")).values.links.find((l) => l.name === "UAV out");
const output = `fmv/out-${outLink.id}`;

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

// The tracks first, then the routes (a route created before its tracks would lose them).
const uav = await track(FRIEND_UAV, "UAV 2", ORBIT[0], UAV_ALTITUDE);
const column = [];
for (const [sidc, name] of [[HOSTILE_TANK, "T-1"], [HOSTILE_TANK, "T-2"], [HOSTILE_TRUCK, "L-1"], [HOSTILE_TRUCK, "L-2"], [HOSTILE_TANK, "T-3"]]) {
  column.push(await track(sidc, name, ROAD[0], 0));
}
const helicopter = await track(HOSTILE_HELICOPTER, "H-1", ROAD[0], HELICOPTER_ALTITUDE);
const orbit = await route("ORBIT 2", ORBIT, UAV_SPEED, UAV_ALTITUDE, "restart", "#1f78b4");
const road = await route("COLUMN", ROAD, COLUMN_SPEED, 0, "stop", "#d4382c");
const air = await route("ESCORT", ROAD, COLUMN_SPEED, HELICOPTER_ALTITUDE, "stop", "#d4382c");
await call("POST", "/api/plugins/simulator/put-on-route", { route: orbit, kind: "single", objects: [uav] });
await call("POST", "/api/plugins/simulator/put-on-route", { route: road, kind: "convoy", spacing: 25, objects: column });
await call("POST", "/api/plugins/simulator/put-on-route", { route: air, kind: "single", objects: [helicopter] });

// uav-simulation: the camera on the UAV, tracking the lead tank (the helicopter above it), with the 3D models on.
for (let i = 0; ; i++) {
  const { outputs } = await call("GET", "/api/plugins/uav-simulation/cameras");
  if (outputs.some((o) => o.id === output)) break;
  if (i === 30) throw new Error(`the output ${output} is not on offer: ${JSON.stringify(outputs)}`);
  await pause(1000);
}
const created = await call("POST", "/api/plugins/uav-simulation/cameras", {
  platform: uav, mode: "trackObject", target: column[0], horizontalFov: FOV,
  frameSize: "1280x720", frameRate: 25, mission: "EMCC DEMO", output, models: true, modelSoftness: 1,
});
const camera = created.id ?? created.camera?.id;
await call("POST", "/api/plugins/simulator/routes/start", {});
await call("POST", `/api/plugins/uav-simulation/cameras/${camera}/start`, {});
await new Promise((resolve) => {
  socket.addEventListener("close", resolve);
  socket.close(1000);
});
console.log(`UAV 2 circles the column; its camera ${camera} tracks T-1 with the 3D models on, and sends on "UAV out" to 127.0.0.1:${PORT}, received by "UAV 2 video"`);
process.exit(0);
