# The Monitor

The Monitor is the workspace in which an administrator sees how emcc is doing: the server's core, every plugin, the certificates, and the workers and tasks that run inside the server. It is the last tab in the top bar, and only users with the right **Settings: administer** see it ([The rights](04-04-rights.md)). The server answers 403 to a request for its data from anyone else.

![The Monitor](../src/images/monitor-overview.png "The Monitor: the Core cards and the table of plugins.")

This part is the Monitor in detail:

- [Reading the Monitor](06-01-reading.md) says what every card, column and detail means.
- [Errors on the Monitor](06-02-errors.md) shows what the errors that can be provoked on purpose look like, what causes each, and what to do.
- [OpenTelemetry](06-03-opentelemetry.md) sends the Monitor's numbers to your own monitoring.

The users' short version, the Status panel in the help menu, shows the first two parts of the Monitor to everyone: see [Status](../src/03-16-status.md) in the User Manual.

## What the Monitor is for

- **To see that emcc is healthy** after an installation, an upgrade or a change of settings: all plugins OK, the certificates in time, the links running.
- **To find out why something does not work.** A user who says that a link shows nothing, or that a plugin's panel is missing, is answered by the plugin's row: its state, its reason, and its counters.
- **To watch the limits:** memory, threads, compute threads, certificates that are about to expire.
- **To tell your own monitoring**, through OpenTelemetry, so that an alarm can be raised without anyone looking at the page.

The Monitor shows the state; the **log**, `logs/emcc.log`, says what happened. Look at both: a row that needs a look says that something is wrong, and the log says what.

## How it updates

The page updates itself every 2 seconds while the tab is open. A line at the right of the plugin table says when it was last updated. Nothing is kept: the Monitor shows the state now, not a history. For a history, use [OpenTelemetry](06-03-opentelemetry.md).
