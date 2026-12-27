# Server services

A **server service** is a request with one answer, from one plugin's server part to another's, asked with a timeout ([ADR-0071](../../adr/0071-server-services-between-plugins.md); SDK 1.14.0, CR-0067). The provider declares it in its manifest, with JSON Schemas of the request and the answer; the askers declare each use. ECore checks every request and answer, sets the deadline and gives every failure a reason. Web parts and the shell never see a server service; the web part's services stay as they are ([services-and-dependencies.md](services-and-dependencies.md)).

The first one is `terrain.heights`: `fmv`'s camera asks `terrain` for a grid of ground heights (ADR-0070; the `terrain` and `fmv` briefs).

## The manifest

Both sides declare it in [`serverServices`](manifest.md#serverservices). A plugin that provides or uses one declares `sdkVersion` `^1.14.0`.

```json
"serverServices": {
  "provides": [{
    "name": "heights", "version": "1.0.0", "title": "Terrain heights",
    "description": "A grid of ground heights over a box in WGS84 … The heights carry no labels.",
    "request": { "type": "object", "additionalProperties": false, "required": ["west", "south", "east", "north", "columns", "rows"], "properties": { … } },
    "answer": { "type": "object", "additionalProperties": false, "required": ["columns", "rows", "spacingMetres", "incomplete", "partlyWithoutData"], "properties": { … } },
    "answerBytes": 4194304
  }],
  "uses": [{ "service": "place-names.lookup", "version": "^2.1.0", "reason": "Names the highest point of a viewshed in its label." }]
}
```

- **The id** is `<plugin-id>.<name>`, so every service has exactly one provider.
- **`version`** is semver. Raise the major version for a change the askers' code must follow; an asker's `version` is a range (`^1.0.0`), as `sdkVersion` is.
- **`request` and `answer`** are object schemas (draft 2020-12), self-contained (a `$ref` only inside, `#/…`), each at most 64 KiB. **`requestBytes`** and **`answerBytes`** are the most bytes each may carry beside its JSON (up to 4 MiB and 16 MiB; absent: none).
- **`description`** says what it answers, its limits, and, if it hands out objects' data, how their labels apply.
- **A use is soft.** The asker loads and starts without the provider; its status names the use (`<service>: not installed`, `<service>: version <v> outside <range>`, `<service>: not running`), and its asks fail. A plugin that cannot work at all without it says so with `dependsOn` on the provider's plugin as well.
- **ECore at load** (model rule 25): each name and each use once, no use of the plugin's own id, and schemas that are self-contained, compile and stay within 64 KiB. Providers start before their askers; a cycle through `serverServices.uses` (with `dependsOn`, `requires` and `uses`) leaves the plugins in it out.

## Server part (Java)

`context.services()` gives `Services` (`dev.emcc.sdk.service`). Call it from the plugin's workers, never from a connection or compute task.

| Type | What it is |
|---|---|
| `Services` | `serve(name, worker, toMessage)`, `ask(service, request, timeout, target, toMessage)`, `watch(service, target, toMessage)`. Constants `MIN_TIMEOUT` 1 ms, `MAX_TIMEOUT` 60 s, `MAX_JSON_BYTES` 64 KiB, `MAX_OUTSTANDING` 64, `MAX_REQUEST_BYTES` 4 MiB, `MAX_ANSWER_BYTES` 16 MiB, `MAX_PROVIDED` 16, `MAX_USED` 32, `MAX_REASON` 256; `checkName`, `checkId`, `checkTimeout` |
| `ServiceData` | `(JsonObject json, Bytes bytes)`, a request or an answer; `ServiceData.of(json)` has no bytes |
| `ServiceCall` | What the provider's worker gets: `service`, `asker` (a plugin id, never a user), `request`, `deadline`, `reply` (a `ReplyTo<ServiceData>`) |
| `ServiceResult` | `Answered(answer)` or `Failed(reason, detail)`: an ask's one result |
| `ServiceFailure` | `NO_PROVIDER`, `STOPPED`, `TIMEOUT`, `BUSY`, `INVALID_REQUEST`, `INVALID_ANSWER`, `NOT_DECLARED`, `VERSION`, `REFUSED`. Switch over it with a `default`: a later version may add one, last |
| `ServiceState` | `Up(service, version)` or `Down(service, reason, detail)`, as `watch` delivers it |

### Serving

```java
// in start(): the service is up from this call on
context.services().serve("heights", heightsWorker, HeightsMsg.Call::new);

// in the worker:
case HeightsMsg.Call(ServiceCall call) -> {
  Box box = Box.from(call.request().json());          // map the JSON to your own records
  call.reply().reply(new ServiceData(header(box), Bytes.of(posts(box))));
  // or: call.reply().fail("outside the data");        // REFUSED, with the reason
}
```

- **Answer once.** The first answer counts; a later one, or one past `call.deadline()`, is dropped, and ECore counts the provider as slow. ECore checks the answer against `answer` and `answerBytes`; one that breaks them reaches the asker as `INVALID_ANSWER`, and the provider's log gets the problem at most once a minute.
- **Give your own asks the time left:** `Duration.between(clock.instant(), call.deadline())`, as an endpoint does with its request's deadline (`clock` an `InstantSource`, `ctx::clock` in tests).
- **Heavy work** goes to a compute task, which posts its result back to the worker; the worker keeps the `ReplyTo` and answers.
- **Down:** `cancel()` on what `serve` returned, the plugin's stop, or the worker's stop for good. Outstanding calls get `STOPPED`. **A restart of the worker** gives the calls its old handler held `STOPPED` at once; the service stays up.
- **The worker's mailbox:** a call it refuses, drops or replaces (`DROP_NEWEST`, `DROP_OLDEST`, `COALESCE_BY_KEY`) is `BUSY` to its asker. Size the mailbox for the askers you expect.
- **No user crosses.** A call serves a plugin, not a user: grant nothing you would refuse a user at your endpoints. **Never take a host, an address or a path from a request** ([ADR-0030](../../adr/0030-offline-first-configurable-hosts.md)): your hosts and folders come from your own settings.

### Asking and watching

```java
context.services().watch("terrain.heights", self, GroundMsg.Terrain::new);   // the state at once, then each change
context.services().ask("terrain.heights", ServiceData.of(box.toJson()), Duration.ofSeconds(2), self, GroundMsg.Heights::new);

case GroundMsg.Heights(ServiceResult.Answered a) -> ground.take(Heights.from(a.answer()));
case GroundMsg.Heights(ServiceResult.Failed f) -> {
  switch (f.reason()) {
    case TIMEOUT, BUSY -> retryLater();
    default -> ground.flat(f.reason() + ": " + f.detail());
  }
}
```

- **One result per ask**, always delivered, whatever your overflow policy. The ask counts among your outstanding asks (CR-0005) until then. `timeout` is 1 ms to 60 s.
- **`watch`** never loses a state and never piles them up: while one waits in your mailbox, a newer one replaces it. Ask when it is `Up`; show the `Down`'s `detail` in your status.
- **The failures:**

| Reason | When | Delivered |
|---|---|---|
| `NO_PROVIDER` | Not installed, left out, not started, stopped, or not serving | At once |
| `STOPPED` | The provider stopped, cancelled its `serve`, or its worker restarted, while the ask was outstanding | At once |
| `TIMEOUT` | No answer by the deadline | At the deadline |
| `BUSY` | Over 64 outstanding from you to this service; your plugin's cap of outstanding asks; or the provider's mailbox did not take the call | At once, or when the call is dropped |
| `INVALID_REQUEST` | Your request breaks the schema, 64 KiB or `requestBytes`; the provider never sees it | At once |
| `INVALID_ANSWER` | The provider's answer breaks its declaration | When answered |
| `NOT_DECLARED` | Your manifest's `serverServices.uses` does not list it | At once |
| `VERSION` | The provider's version is outside your range | At once |
| `REFUSED` | The provider refused; `detail` is its reason | When refused |

- **Objects' data:** if a provider hands out objects' data, keep their labels as you keep those of objects you read from the store ([permissions-and-labels.md](permissions-and-labels.md)).

## Testing

`FakePluginContext.services()` gives a `FakeServices`, with ECore's checks and failures in virtual time. Give it your manifest's `serverServices`:

```java
JsonObject manifest = (JsonObject) TestJson.parse(Files.readString(Path.of("../plugin.json")));
var ctx = FakePluginContext.builder("fmv").serverServices(manifest.getObject("serverServices")).build();
```

**As an asker:** register the provider, or none, and answer its calls when you choose.

```java
ServiceContract heights = ServiceContract.read(Path.of("../../terrain/plugin.json"), "heights");
ctx.services().provider("terrain.heights", "1.0.0", heights.declaration());
ctx.runUntilIdle();                                                  // the plugin asks
FakeServices.Call call = ctx.services().calls("terrain.heights").getFirst();
call.answer(new ServiceData(header, Bytes.of(posts)));               // or refuse("…"), or ctx.advance(…) to TIMEOUT
ctx.services().stop("terrain.heights");                              // open calls STOPPED; watch's Down "not running"
ctx.services().remove("terrain.heights");                            // "not installed"
```

**As a provider:** ask your own service as another plugin would; the asker is `FakeServices.TEST_ASKER`.

```java
FakeServices.Asked asked = ctx.services().ask("terrain.heights", ServiceData.of(box), Duration.ofSeconds(2));
ctx.runUntilIdle();
assertThat(asked.result()).isInstanceOf(ServiceResult.Answered.class);
assertThat(ctx.services().invalidAnswers("heights")).isZero();
```

**The contract check:** `ServiceContract.read(pluginJson, name)` reads a provider's declaration; `requestProblem(data)` and `answerProblem(data)` give `null` or the first problem as `<JSON pointer>: <problem>`, with the sizes. The asker's test checks the requests it builds, the provider's test its answers, so the two plugins' records stay alike. It checks [`PayloadCheck`](../../../server/plugin-sdk/testkit/src/main/java/dev/emcc/sdk/testkit/PayloadCheck.java)'s subset of JSON Schema (`type`, also a list, `properties`, `required`, `additionalProperties`, `items`, the bounds, `enum`, `const`, a local `$ref`); **ECore checks the whole schema**. The fake runs the same checks. Left to ECore: rule 25 across plugins, the start order and cycles.

## See also

[manifest.md#serverservices](manifest.md#serverservices) · [services-and-dependencies.md](services-and-dependencies.md) · [workers.md](workers.md) · [testing.md](testing.md) · [monitor.md](monitor.md) (the Monitor shows each service's provider, its askers, asks a minute, failures by reason and answer times)
