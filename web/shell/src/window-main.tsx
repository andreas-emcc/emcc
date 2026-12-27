/**
 * SDK 1.14.0 (CR-0068 part 1; ADR-0072 point 1): the window page's entry, `/window.html`. It shows one
 * view of one plugin, named in the address's hash (`windows/address.ts`).
 */
import { bootWindow } from './windows/boot.tsx';
import { withSessionHeader } from './time/temporal.ts';
import '@emc2/plugin-sdk/components.css';
import './tokens.css';
import './shell.css';
import './shell-look.css'; // right after shell.css (T-199)

const root = document.getElementById('root');
if (!root) {
  throw new Error('Element #root is missing from window.html');
}

const shell = bootWindow({ rootElement: root });
// As in the main page: requests to the plugins' endpoints name the page's live session (SDK 1.4.0).
window.fetch = withSessionHeader(window.fetch.bind(window), () => shell.connection?.session ?? null, window.location.origin);