# OTLP export of ECore's metrics (M10 C6)

The CDA's design note for the M10 plan's point 16, within ADR-0013. It needs no new ADR: ADR-0013 already chooses OpenTelemetry and OTLP, and every choice below is one ADR-0013 leaves open. Owner's answers (in the CDA's session, 2026-11-24): our own OTLP/HTTP JSON, metrics only, this note's place, and A1 to A6 as below.

## 1. What it is

ECore sends the numbers the Monitor already shows (`MonitorSnapshot`) to an OpenTelemetry collector, as OTLP metrics over HTTP with the JSON encoding (`POST <endpoint>/v1/metrics`, `Content-Type: application/json`). **Off by default**, so emcc works offline as before. No traces, no logs, no plugin API in M10.

Why our own encoding and not the OpenTelemetry Java SDK: the snapshot already holds every number, so a small encoder (about 300 lines) does the job with no new dependency, nothing to download or pin, and no SDK threads to feed ECore's executors (only `dev.emcc.ecore.runtime` creates threads). The JDK's `HttpClient` runs its work on the runtime's I/O executor, as `PluginHttp`'s does; like that one, it keeps one selector thread of the JDK's own. OTLP/HTTP JSON is part of the OTLP specification and every collector accepts it.

## 2. Settings (A1, A2)

In `settings/emcc.properties`, read once at the start:

| Key | Default | Meaning |
|---|---|---|
| `emc2.telemetry.otlp.endpoint` | empty: off | The collector's base URL, `http://` or `https://`; `/v1/metrics` is added, as OTLP's base endpoint rule says. No user info, query or fragment |
| `emc2.telemetry.otlp.interval` | `30s` | How often to send; 5 s to 1 h |

- A wrong value stops the start with a message naming the key, as other settings do.
- `https` uses the JDK's trust store. No TLS credential and no auth headers in M10: a token would be a secret, and ADR-0060 keeps secrets out of settings. The collector runs on loopback or a trusted network.
- The host comes from settings only, never from a request, a message or an object (as ADR-0030 asks of plugins).

## 3. What is sent (A3, A4)

**Resource:** `service.name=emcc`, `service.version` = the release's name, `service.instance.id` = a random UUID per start.

**Metrics** (scope `dev.emcc.ecore`). Gauges for values now; cumulative, monotonic sums for counters since the start:

- **Plugins**, attribute `emcc.plugin.id`: `emcc.plugin.running` (0 or 1, with `emcc.plugin.state`); asks outstanding and refused; timers active and refused.
- **Workers**, attributes `emcc.plugin.id` (`core` for ECore's own), `emcc.worker.name`, `emcc.worker.state`: queued and capacity (gauges); accepted, dropped, evicted, coalesced, processed, failures, hung and restarts (sums); handler time (a sum in seconds) and the longest handler call (a gauge in seconds).
- **Connection and compute tasks**, attributes `emcc.plugin.id`, `emcc.task.kind` (`connection` or `compute`), `emcc.task.name`, `emcc.task.state`: restarts, queued, lost and coalesced; each counter the task reports, as `emcc.task.counter` with `emcc.counter.name`. A plugin's compute threads: declared, allowed, running, and refusals by reason.
- **ECore and the JVM:** uptime; heap used, committed and max; platform threads; processors; the allocation total and ECore's sampled share, as the Monitor shows them; live sessions; layers, objects and the store's sequence number; compute threads cap and held.
- **Thinning out old history** (ADR-0073 point 11, M12; only with the picture in PostgreSQL): `emcc.history.thinning.running` (0 or 1, with `emcc.history.thinning.state`: `off`, `idle`, `running` or `failed`), and the last run's `emcc.history.thinning.partitions` (days thinned), `emcc.history.thinning.events.removed` and `emcc.history.thinning.freed` (bytes), all gauges; while a run goes on they are its figures so far.

**Never sent:** object or layer data, security labels, user names or ids, settings values, task details (addresses, peers) and the plugins' status texts. Task names are the plugin's own; a link's name typed by an admin can be one, which S1 should look at.

## 4. How it runs (A5)

- `ecore/monitor/OtlpExport`, started by ECore when the endpoint is set and closed with it.
- An ECore timer fires every interval. It takes `Monitor.snapshot()`, encodes it with Jackson and sends it with its own `HttpClient`: no redirects, connect and request timeouts of 10 s, completions on the runtime's I/O executor (as `PluginHttp`).
- At most one send in flight. If the last one has not finished, that interval is skipped and counted.
- A failed send (no connection, a timeout, a status other than 2xx) is not retried; the next interval sends the current numbers again. It is logged once per change of state (ok to failing, failing to ok), not each time.
- No lock is held while encoding or sending (rule C4 untouched).

## 5. In the Monitor

`MonitorSnapshot.Core.telemetry` holds the export's state: `off`, `waiting`, `ok` or `failing`, the endpoint, the interval, the last working send's time, the last error, and how many were sent, failed and skipped. The Monitor's Core shows it as an OpenTelemetry tile, as the HTTPS one. The Monitor is for `settings.admin` only, as before.

## 6. Tests (A6)

- ECore: the encoder against the OTLP JSON shape (resource, scope, gauges and sums, attributes, nothing labelled); the sender against a small HTTP server in the test (sent, failing, recovering, skipped while one is in flight, the logging once per change); the settings' checks.
- App: the keys reach ECore; a wrong value stops the start.
- Shell: the Monitor's line in each state.
- The ITA's T6 later sends to the ESA's collector (E1).
