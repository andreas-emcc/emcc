# ADR-0071: Server services between plugins: declared in the manifests, typed by schemas, asked with a timeout

- Status: **Accepted** (owner, ASB A, 2026-12-10; proposed by the ACA the same day), for M12, in SDK 1.14.0 through the PDA's CR. It is the mechanism the owner chose with ARR B (2026-12-10), with heights as its first use (ADR-0070). The options are in `docs/architecture/wms-heights.md`, section 5.
- Date: 2026-12-10
- Deciders: Owner (advised by the ACA). ARR B (2026-12-10, in the MCA's session); the ACA had recommended a typed height service instead.
- Extends: ADR-0004 (workers, messages, timeouts), ADR-0021 (leaf locks), ADR-0030 (hosts), ADR-0049 (folders), ADR-0059 point 3 (declared kinds checked by ECore), ADR-0064 (compute tasks). Closes the server half of the plugin gap analysis' G7 and part of G3.

## Context

On the server, two plugins exchange only what the SDK defines (gap analysis G3):
- **Channels** carry declared items one way, to output links. An item is JSON of at most 64 KiB, and the inbox keeps only the newest item per key (ADR-0037, ADR-0059 point 3).
- **Topics** need the same payload class on both sides, and plugins share only the SDK's classes.
- **`provides`, `requires` and `uses`** name *web* service keys, which the shell resolves in the browser.

ARO A makes `terrain` the camera's source of heights, so `fmv`'s server part must ask `terrain`'s for a grid of heights and get it back within a timeout. The owner chose a general mechanism for that (ARR B), not one made for heights alone. It must:
- be declared in the manifests;
- carry typed messages;
- say what happens when the provider is missing, stopped or slow;
- keep ADR-0004: no threads, immutable messages, and a timeout on every request.

## Decision

1. **A server service** is something one plugin's server part offers others' server parts, as a request with one answer.
   - **Its id** is `<plugin-id>.<name>`: the providing plugin's own id first, so every service has exactly one provider.
   - **It is server to server only.** Browsers and web parts never see it, and web services stay as they are.
2. **The provider declares it** in a new manifest key, `serverServices.provides` (an array of 1 to 16). Each entry has:
   - **`name`:** the name pattern; the id is `<plugin-id>.<name>`;
   - **`version`:** semver. A change the askers' code must follow raises the major version;
   - **`title`** (1 to 64 characters) and **`description`** (1 to 512): what it answers, its limits, and how labels apply if it hands out objects' data;
   - **`request`** and **`answer`:** JSON Schemas (draft 2020-12) of objects, self-contained, as `channelKinds`' payloads are;
   - **`requestBytes`** (0 to 4 MiB) and **`answerBytes`** (0 to 16 MiB): the most bytes each may carry beside its JSON; 0 means none.
3. **The asker declares each use** in `serverServices.uses`, with:
   - **`service`:** the id;
   - **`version`:** a range, e.g. `^1.0.0`;
   - **`reason`:** 1 to 512 characters, shown in the Monitor.

   **A use is always soft.** The asker loads and starts without the provider. A plugin that cannot work at all without it says so with `dependsOn` on the provider's plugin as well.
4. **ECore at load:**
   - it checks the schemas, which must compile;
   - it starts providers before their askers;
   - it refuses a cycle through `serverServices.uses`, as through `dependsOn`, `requires` and `uses`, and leaves the plugins in the cycle out, as `dependsOn` does;
   - **a use whose provider is not installed, or whose version is outside the range,** is named in the asker's status (`<service>: not installed`, or `<service>: version <v> outside <range>`), and its asks fail (point 7). The asker still loads.
   - **The shell ignores `serverServices`.**
5. **Typed messages:**
   - **The two parts:** a request and an answer are each a JSON object plus an optional immutable `Bytes`. No shared arrays (ADR-0004).
   - **ECore checks them:**
     - each JSON against the provider's schema, at most 64 KiB;
     - each `Bytes` against the declared size;
     - a request when it is asked, and an answer when it is given, as it checks a declared channel item (ADR-0059 point 3).
   - **Mapping:** each plugin maps the JSON to records of its own, since plugins share no code. The provider's brief, or for an outside plugin its documentation, fixes the shapes.
6. **The calls** (Java SDK; the PDA's CR shapes the names):
   - **The provider:** `services().serve(name, worker, toMessage)`.
     - Its worker gets each call: the request, its **deadline** on ECore's clock, and a `ReplyTo`.
     - It answers once: an answer, or a refusal with a short reason.
     - It gives any ask of its own the time left, as an endpoint does.
     - Heavy work goes to its compute workers. A compute task (ADR-0064) posts its result back to the worker, which answers: the `ReplyTo` stays with the worker.
     - Until it serves, the service is down.
   - **The asker:** `services().ask(service, request, timeout, target, toMessage)`.
     - Exactly one result arrives in `target`'s mailbox: the answer, or a failure with its reason. **It is always delivered,** never dropped or coalesced by the asker's overflow policy, as the answers to asks are.
     - **The timeout is required,** from 1 ms to 60 s, the endpoints' cap. The ask counts among the plugin's outstanding asks (CR-0005).
   - **Watching:** `services().watch(service, target, toMessage)` tells the asker when the service comes up or goes down, so it never polls.
7. **Failures**, each the asker's single result:

   | Reason | When | Delivered |
   |---|---|---|
   | `NO_PROVIDER` | Not installed, left out, not started, stopped, or not yet serving | At once |
   | `STOPPED` | The provider stopped while the ask was outstanding | At once |
   | `TIMEOUT` | No answer by the deadline. A later answer is dropped and counted (a slow provider) | At the deadline |
   | `BUSY` | More than 64 asks outstanding from this asker to this service; the plugin's cap of outstanding asks reached (CR-0005); or the provider's mailbox did not take the call, whether its overflow policy refused it, dropped it or replaced it (`DROP_OLDEST`, `COALESCE_BY_KEY`): never a silent `TIMEOUT` | At once, or when the call is dropped |
   | `INVALID_REQUEST` | The request breaks the schema or the size. It is never delivered | At once |
   | `INVALID_ANSWER` | The provider's answer breaks them; the provider's status counts it | When answered |
   | `NOT_DECLARED` | The asker's manifest does not list the use | At once |
   | `VERSION` | The provider's version is outside the asker's range | At once |
   | `REFUSED` | The provider refused, with its reason | When refused |
8. **Rules:**
   - **ADR-0004:** no threads, and immutable messages. Every ask has a timeout, and no one waits on another plugin.
   - **ADR-0021 and C4:** ECore holds no lock across a call. Any lock of its routing is a leaf lock.
   - **ADR-0030 and ADR-0049:** a request is a message like any other. A provider never takes from it a host, an address or a path to use, and its outbound hosts and folders come from its own settings.
   - **No user crosses:** a service serves plugins, not users. No user's identity or permission travels with a call, and a provider grants nothing it would refuse a user at its endpoints.
   - **Objects' data:** a provider that hands out objects' data says in its `description` how their labels apply. The asker keeps the labels as it keeps those of objects it reads from the store.
9. **The Monitor shows, per service:**
   - its provider, up or down, and its version;
   - its askers with their reasons;
   - asks a minute, failures by reason, and the median and 95th-percentile answer times.

   Both plugins' entries show their side.
10. **The test kit** (the PDA's) gives:
    - **a fake service registry:** a test registers a provider, or none, and sees the asks;
    - **a contract check:** a request or an answer against a provider's manifest schemas, so the asker's records and the provider's stay alike.
11. **From SDK 1.14.0** (opened by CR-0065 part 2), through a new CR of the PDA's.
    - A plugin that provides or uses a service declares `sdkVersion` `^1.14.0`.
    - The first use is `terrain.heights` (ADR-0070).

## Alternatives considered

- **A typed service the SDK defines for each need, e.g. `emc2.heights`** (the ACA's recommendation for heights; not chosen, ARR B): a smaller contract each time, but an SDK change for every new service, and none for outside plugins.
- **The existing `provides`, `requires` and `uses` for server keys too:** one list, but the shell resolves those in the browser, would have to skip server keys, and has no place for the schemas. A separate key keeps web and server apart.
- **Channels with a reply:** a channel serves an output link to the outside world, carries 64 KiB, and keeps only the newest item per key. It has no answer and no timeout.
- **Shared Java interfaces in a common jar:** plugins share no code and load in separate class loaders. A shared jar would tie their builds and versions together.
- **HTTP between plugins' endpoints over loopback:** it needs a user and a permission, carries no deadline of the asker, and goes through the network stack for nothing.

## Consequences

- **PDA:**
  - the CR for SDK 1.14.0: the manifest key with its schema and rules;
  - the Java API (`services()`, the call, the result and its reasons, `watch`);
  - the test kit's fake and contract check;
  - the manifest reference and a page in `docs/plugins/`;
  - the briefs of the first use (ADR-0070).
- **CDA:**
  - ECore's registry and routing:
    - the load checks and the start order;
    - the schema and size checks;
    - the deadlines and timeouts;
    - the immediate failures, and `STOPPED` on a provider's stop;
    - `watch`;
  - the Monitor's lines;
  - the shell ignoring `serverServices`.
- **SRA:**
  - a plugin flooding another (`BUSY`, the caps);
  - a provider's answer checked before delivery;
  - no host, path or user from a request;
  - schemas that cannot be compiled or are too large.
- **ITA:** through the first use: a provider missing, stopped and slow, as `fmv` sees them.
- **Outside plugins** get services of their own on the server (G7's server half). The gap analysis' G7 row is the ACA's to update when this is accepted.
