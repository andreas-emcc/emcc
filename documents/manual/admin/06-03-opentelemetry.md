# OpenTelemetry

emcc can send the numbers that the [Monitor](06-00-monitor.md) shows to an **OpenTelemetry collector**, so that your own monitoring can draw them, keep them and raise an alarm on them. It is **off** until you give it the address of a collector, and then emcc sends nothing else than these numbers.

Two settings in `settings/emcc.properties`, in the group Monitor, say how. The server reads them when it starts, so **restart the server** after a change:

| Setting | What it does | Default |
|---|---|---|
| `emc2.telemetry.otlp.endpoint` | The base address of the collector, with `http://` or `https://`, for example `http://127.0.0.1:4318`. emcc adds `/v1/metrics` to it. It must have no user name, no query and no fragment. **Empty means off** | Empty |
| `emc2.telemetry.otlp.interval` | How often the numbers are sent, from `5s` to `1h` (for example `30s`, `5m`) | `30s` |

A value that is not allowed **stops the server at its start**, and the message names the setting, for example *emc2.telemetry.otlp.\*: the interval must be 5 s to 1 h*. Correct the line and start again.

**What is sent.** The numbers go to `<endpoint>/v1/metrics` as **OTLP over HTTP, with JSON**, and as metrics only: no traces and no logs. The server sends them with its own connection, not through a plugin. They are the server's: how long it has run, the memory and the threads, how many objects and layers there are, how many browsers are connected, and for each plugin and each worker, task and compute thread the state and the counts that the Monitor shows. A send is about 200 kilobytes with twenty plugins. **Never sent:** objects, layers, security labels, user names, setting values, the addresses and ports of the links and the status texts of the plugins. A plugin's name and the names of its workers and tasks are sent, and the name of a link is one of the names of its task, so do not put anything secret in a link's name.

**No login to the collector.** emcc sends no user name, token or certificate with the numbers, because a secret does not belong in `emcc.properties`. Run the collector on this computer (`127.0.0.1`), or on a network that you trust. `https` works with the certificates that Java trusts, which are the ones in its own store: a collector with a certificate of your own needs that certificate in it.

**Where to see that it works.** The Monitor has a tile **OpenTelemetry** among the cards of the Core:

| The tile says | It means |
|---|---|
| **Off** — *no collector is set* | `emc2.telemetry.otlp.endpoint` is empty |
| **Waiting** — *nothing sent yet*, with the address and the interval in seconds | The endpoint is set and the first send has not been made yet |
| **Sending** — *sent*, with the time of the last send, the address, the interval, and how many sends have worked and failed | The collector answers |
| **Failing** — *not sending*, with the reason, for example *ConnectException* when nobody answers at the address, *nothing sent yet* or the time of the last send that worked, and the counts | The last send did not work. emcc sends again at the next interval, and does not keep the numbers that it could not send |

The log says it **once for each change**: one line *OTLP export … failed* when the sending stops working, and one when it works again, not one for each send that fails. A send that has not finished when the next is due is skipped, and counted.
