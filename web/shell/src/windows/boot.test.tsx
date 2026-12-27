import { definePlugin, serviceKey, type PluginContext, type ServiceKey } from '@emc2/plugin-sdk';
import { cleanup, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { pluginEntry, socketFactory } from '../testing/fakes.ts';
import { windowEntries } from '../plugins/plan.ts';
import { windowAddress } from './address.ts';
import { bootWindow } from './boot.tsx';
import type { ChannelLike } from './host.ts';

const label = { policyIdentifier: { name: 'NATO' }, classification: 'UNCLASSIFIED' };
const config = { defaultLabel: label, loginMode: 'none', user: { id: 'local', name: 'Local user' } };

function server(routes: Record<string, unknown>): typeof fetch {
  return vi.fn((input: RequestInfo | URL) => {
    const path = typeof input === 'string' ? input : input instanceof URL ? input.pathname : input.url;
    if (path in routes) {
      const answer = routes[path];
      return Promise.resolve(answer instanceof Response ? answer : Response.json(answer));
    }
    if (path.startsWith('/api/user-documents/')) return Promise.resolve(Response.json({ problem: 'no such document' }, { status: 404 }));
    return Promise.resolve(new Response('', { status: 404 }));
  });
}

const quiet: ChannelLike = { postMessage: () => undefined, addEventListener: () => undefined, removeEventListener: () => undefined, close: () => undefined };

function start(hash: string, answers: typeof fetch, modules: Record<string, unknown>) {
  const rootElement = document.createElement('div');
  document.body.append(rootElement);
  const sockets = socketFactory();
  const imported: string[] = [];
  const shell = bootWindow({
    rootElement, hash, fetch: answers, createSocket: sockets.create, location: { protocol: 'http:', host: 'emc2.test:8080' },
    loadStyle: () => Promise.resolve(),
    importModule: (url) => {
      imported.push(url);
      const id = /^\/plugins\/([^/]+)\/web\//.exec(url)?.[1] ?? '';
      const module: unknown = modules[id];
      return module === undefined ? Promise.reject(new Error(url)) : Promise.resolve({ default: module });
    },
    windows: { channel: () => quiet, storage: null },
  });
  return { shell, sockets, imported };
}

const hashOf = (plugin: string, viewId: string, key: string, params = {}) => {
  const address = windowAddress({ plugin, viewId, key, params });
  return address.slice(address.indexOf('#'));
};

const KEY: ServiceKey<{ readonly hello: string }> = serviceKey('greeter.greeting', 'one');

afterEach(() => {
  cleanup();
  document.body.innerHTML = '';
  document.title = '';
});

describe('a window page', () => {
  it('loads only its plugin, the plugins it depends on and the providers of what it requires, and shows the view alone', async () => {
    const contexts: PluginContext[] = [];
    const fmv = definePlugin({
      async activate(ctx) {
        contexts.push(ctx);
        const greeting = await ctx.services.get(KEY);
        ctx.ui.addControlPanel({ id: 'list', title: 'List', component: () => <p>the main page&apos;s panel</p> });
        ctx.windows?.addView({
          id: 'video', title: 'Video', component: (props) => {
            const link = typeof props.params['link'] === 'string' ? props.params['link'] : '?';
            return <p onClick={() => { props.setTitle('Hawk 1'); }}>{`${link} in ${props.windowKey}, ${greeting.hello}`}</p>;
          },
        });
      },
    });
    const greeter = definePlugin({ activate(ctx) { ctx.services.provide(KEY, { hello: 'hi' }); } });
    const plugins = [
      pluginEntry('fmv', { requires: ['greeter.greeting'], uses: ['other.thing'] }),
      pluginEntry('greeter', { provides: ['greeter.greeting'] }),
      pluginEntry('other', { provides: ['other.thing'] }),
      pluginEntry('map', {}),
    ];
    const { shell, imported } = start(hashOf('fmv', 'video', 'video-l1', { link: 'l1' }),
      server({ '/api/plugins': plugins, '/api/config': config }), { fmv, greeter, other: definePlugin({ activate() {} }) });
    await shell.ready;

    expect(imported.sort()).toEqual(['/plugins/fmv/web/index.js', '/plugins/greeter/web/index.js']);
    expect(await screen.findByText('l1 in video-l1, hi')).toBeTruthy();
    expect(screen.queryByText("the main page's panel")).toBeNull();
    expect(document.title).toBe('Video – emcc');
    screen.getByText('l1 in video-l1, hi').click();
    await waitFor(() => { expect(document.title).toBe('Hawk 1 – emcc'); });
    const context = contexts[0];
    expect(context?.windows?.current).toEqual({ viewId: 'video', key: 'video-l1', params: { link: 'l1' } });
    expect(context?.workspace.current.id).toBe('core.view');
    // a key it only uses rejects at once: those parts are not loaded here (CR-0068 part 1)
    await expect(context?.services.get(serviceKey<unknown>('other.thing', 'one'))).rejects.toThrow('no loaded plugin provides other.thing');
  });

  it('says "Logged out" and stops the view when the login ends', async () => {
    const fmv = definePlugin({ activate(ctx) { ctx.windows?.addView({ id: 'wall', title: 'Wall', component: () => <p>the wall</p> }); } });
    const { shell, sockets } = start(hashOf('fmv', 'wall', 'wall'), server({ '/api/plugins': [pluginEntry('fmv')], '/api/config': config }), { fmv });
    await shell.ready;
    await screen.findByText('the wall');
    sockets.last().drop(4401); // the server ends the login
    expect(await screen.findByRole('heading', { name: 'Logged out' })).toBeTruthy();
    expect(screen.queryByText('the wall')).toBeNull();
  });

  it('says why when its address names no window, its plugin has no such view, or the server refuses', async () => {
    start('#plugin=fmv&key=wall', server({}), {});
    expect((await screen.findByRole('alert')).textContent).toBe("This address is not one of emcc's windows: it names no window view.");
    document.body.innerHTML = '';

    const fmv = definePlugin({ activate() {} });
    const { shell } = start(hashOf('fmv', 'wall', 'wall'), server({ '/api/plugins': [pluginEntry('fmv')], '/api/config': config }), { fmv });
    await shell.ready;
    expect((await screen.findByRole('alert')).textContent).toBe('fmv has no window wall.');
    document.body.innerHTML = '';

    const refused = start(hashOf('fmv', 'wall', 'wall'), server({ '/api/plugins': new Response('', { status: 401 }), '/api/config': config }), {});
    await refused.shell.ready;
    expect(await screen.findByRole('heading', { name: 'Logged out' })).toBeTruthy();
  });
});

describe('windowEntries', () => {
  it('takes the plugin, its dependencies and the providers of its requires, each with theirs, not those of its uses', () => {
    const entries = [
      pluginEntry('a', { dependsOn: ['b'], requires: ['k1'], uses: ['k3'] }),
      pluginEntry('b', {}),
      pluginEntry('c', { provides: ['k1'], requires: ['k2'] }),
      pluginEntry('d', { provides: ['k2'] }),
      pluginEntry('e', { provides: ['k3'] }),
      pluginEntry('f', { provides: ['k1'], active: false }),
    ];
    expect(windowEntries(entries, 'a').map((e) => e.id)).toEqual(['a', 'b', 'c', 'd']);
    expect(windowEntries(entries, 'gone')).toEqual([]);
  });
});
