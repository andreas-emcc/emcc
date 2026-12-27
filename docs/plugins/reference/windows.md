# Windows

A plugin's web part can show one of its own **views** in a separate browser window, without the map: the FMV wall, one video, later perhaps a table ([ADR-0072](../../adr/0072-plugin-windows-and-the-video-wall.md); web SDK 1.14.0, CR-0068 part 1). The shell serves the window as a page of its own. It loads only that plugin's web part (and the parts it `requires`), shows the view alone with the look and the user's display settings, and has **its own live connection**, like a second tab, logged in by the same session cookie. For a window inside the page, use `FloatingWindow` ([panels-and-workspaces.md](panels-and-workspaces.md)).

## Web part (TypeScript)

`ctx.windows` gives `Windows` ([`windows.ts`](../../../web/plugin-sdk/src/windows.ts)). It is optional in 1.14.0 (`ctx.windows?.…`): the freeze kept it so (the owner, AXN, 2026-12-21), and the shell always gives it. Making it required waits for the next SDK version; the JSDoc's "required from it" is out of date until then.

| Member | What it does |
|---|---|
| `addView(view)` | Registers a view `{ id, title, component }` while the plugin activates, as `addPanel` does. `id`: lowercase words joined by hyphens, at most 32 characters, once per plugin; `title`: 1 to 64 characters. Returns what removes it. A bad or repeated id throws |
| `open(viewId, { key, params?, title?, width?, height? })` | Opens a window of one of the plugin's **own** views. Resolves to `'opened'`, `'focused'` (a window with this key was open, wherever it was opened from; it comes to the front with its parameters unchanged) or `'blocked'` (the browser blocked the pop-up). Throws for an unknown view, a bad key or parameters over `WINDOW_PARAMS_MAX` |
| `current` | In a window page, `{ viewId, key, params }`; `null` in the main page |
| `post(message)` | Sends JSON, at most `WINDOW_MESSAGE_MAX` bytes, to the plugin's other pages in the same browser and origin (the main page and its windows, not the sender) |
| `onMessage(listener)` | Gets each message with `from.key`, the sending window's key, or `null` for the main page |

**Constants and checks:** `WINDOW_PARAMS_MAX` (4 096 bytes) and `WINDOW_MESSAGE_MAX` (65 536 bytes), as compact UTF-8 JSON; `WINDOW_OPEN_SIZE` (960 × 600 CSS pixels, a new window's size unless `open` gives one). `windowViewProblem`, `windowKeyProblem`, `windowParamsProblem` and `windowMessageProblem` give the reason the shell and the test kit refuse a value, or `null`.

### Registering and opening

```tsx
export function activate(ctx: PluginContext): void {
  ctx.windows?.addView({ id: 'wall', title: 'FMV wall', component: Wall });
  ctx.windows?.addView({ id: 'video', title: 'FMV video', component: Video });
  if (ctx.windows?.current) return;                  // a window page: the view is all it shows
  ctx.ui.addPanel({ … });                            // the main page's panel, with its "Wall" button
}

async function openWall(ctx: PluginContext): Promise<void> {
  const result = await ctx.windows?.open('wall', { key: 'wall', width: 1280, height: 720 });
  if (result === 'blocked') ctx.notify({ severity: 'warning', message: 'The browser blocked the window; allow pop-ups for emcc.' });
}

function Video(props: WindowViewProps): ReactNode {
  const link = typeof props.params.link === 'string' ? props.params.link : null;   // untrusted: check it
  …
}
```

- **The key** is 1 to 64 letters, digits, `.`, `_` or `-`, e.g. `wall` or `video-<link id>`: **one window per key** in a browser. Opening the same key again brings that window to the front. A window the user closed is not open.
- **The size** given to `open` is used the first time only, and the shell keeps it within the screen. After that the shell restores the size and position it kept for this plugin and key, in this browser.
- **`'blocked'`** is a result to show ("Allow pop-ups for emcc"), not an error.
- **The title** is `<title> – emcc`; a view sets its own with `props.setTitle(…)`.

### In a window page

- **What works as in the main page:** settings, the user, the time, the live picture, changes, objects, user documents, display and theme, and services of the plugins it `requires` (a key it only `uses` rejects at once, since those parts are not loaded).
- **What is ignored:** what draws in the main page (panels, control panels, top bar items, map overlays, the map view, settings panels and fields) is accepted, not shown, and its `Unsubscribe` works. Skip such work when `ctx.windows.current !== null`.
- **No workspace and no map:** `ctx.workspace` is View's.
- **Logging out:** the window says "Logged out" and stops the view.
- **Each window is its own page.** A stream it plays is one more viewer, and one more of the browser's six connections to emcc while it plays (ADR-0072 point 7).

### Untrusted input

A window's **parameters** and the channel's **messages** are input to the view, like a URL's query:
- the view checks them (types, lengths, known ids) and shows a message for a value it does not know;
- **a host, a path or a user is never taken from them** ([ADR-0030](../../adr/0030-offline-first-configurable-hosts.md)): take an id, and look up what it names from your own server part or list;
- the parameters may reach the window's address, so they carry **no secret**.

## Testing

`createFakeContext()` gives `windows` ([testing.md](testing.md)):

```tsx
const ctx = createFakeContext({ pluginId: 'fmv' });
activate(ctx);
expect(ctx.windowViews.map((v) => v.id)).toEqual(['video', 'wall']);
await clickWall();
expect(ctx.windowOpens.at(-1)).toMatchObject({ viewId: 'wall', options: { key: 'wall' }, result: 'opened' });
ctx.setWindowOpenResult('wall', 'blocked');           // the next open of 'wall' is blocked
ctx.closeWindow('wall');                               // the user closed it: the next open is 'opened'

// a window page
const page = createFakeContext({ pluginId: 'fmv', windowPage: { viewId: 'video', key: 'video-1', params: { link: '1' } } });
render(<Video {...windowViewProps(page)} />);
page.deliverWindowMessage({ focus: '2' }, null);       // from the main page
expect(page.windowPosts).toEqual([]);                  // what the view posted
```

By default the fake answers `'opened'` for a key, then `'focused'` while that key's window is open, as the shell does.

## See also

[panels-and-workspaces.md](panels-and-workspaces.md) (panels, `FloatingWindow`) · [permissions-and-labels.md](permissions-and-labels.md) · [streams.md](streams.md) · the `fmv` brief's section 15 (the wall and the video window)
