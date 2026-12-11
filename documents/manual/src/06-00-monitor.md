# The Monitor workspace

The Monitor shows how emcc is doing: the server, each plugin, and the workers that run inside the server. It is for administrators. It is the last tab in the top bar, and only users with the right to administer settings see it. The page updates itself every 2 seconds while the tab is open.

![The Monitor](images/monitor-overview.png "The Monitor tab: the Core cards and the table of plugins.")

The [Status](03-16-status.md) panel, from the help menu, is a short version of the first two parts of this page, for everyone.

## What it shows

- **Core:** eleven cards with the state of the server's core: how long it has run, how many objects and layers it holds, how many browsers are connected, the memory and the threads, the compute threads, HTTPS, the OpenTelemetry export where the picture is kept (and, with PostgreSQL, whether it can be saved) and the 3D models.
- **TLS credentials:** the certificates that the server's links use, and when each expires, where there are any.
- **Plugins:** one row for each plugin, with its state: **OK**, **Degraded** (it works with limits, and says why) or **Disabled** (it was refused at the start). A row that needs a look has the tag **Check**, and a plugin that has failed or is disabled has the tag **Problem**. The tab **Problems** lists them. Click a plugin's name to open more about it.
- **Core workers:** the workers inside the server, with their queues and their failures.

The map view says "drawn without a GPU" when the computer has no graphics card. That is not an error.

## More

Every card, column and detail, with examples of the errors that can show there and what to do about them, is in [The Monitor](../admin/06-00-monitor.md) in the Administrators Manual: [Reading the Monitor](../admin/06-01-reading.md), [Errors on the Monitor](../admin/06-02-errors.md) and [OpenTelemetry](../admin/06-03-opentelemetry.md). For problems that are not about the server, see [Known limits and troubleshooting](90-02-limits.md).
