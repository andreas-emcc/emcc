import { useEffect, useRef, type ReactNode } from 'react';

/** What the window says when the browser refuses the pop-out (brief section 11 function 34). */
export const BLOCKED_TEXT = 'The browser blocked the pop-out window; allow pop-ups for emcc';

/** How often a pop-out is checked for having been closed, beside its `pagehide`. */
export const CLOSED_CHECK_MILLISECONDS = 500;

/** A pop-out window and the element in it that the video is rendered into. */
export interface PopOut {
  readonly win: Window;
  readonly container: HTMLElement;
}

/** Whether this browser can copy a playing video into another window (`HTMLMediaElement.captureStream`). */
export function canPopOut(): boolean {
  return typeof (HTMLMediaElement.prototype as { captureStream?: unknown }).captureStream === 'function';
}

/**
 * Opens the pop-out (M10's F7, brief section 11 function 34): a window of the same origin (an empty
 * one, `about:blank`, which takes the opener's origin; nothing is loaded from anywhere), without
 * `noopener` so that this window renders into it. Its title is "emcc FMV: <name>"; the shell's style
 * sheets and the root's attributes (the look, the theme) are copied in, so it keeps the theme. Null
 * when the browser blocks it.
 */
export function openPopOut(key: string, title: string): PopOut | null {
  const win = window.open('', `emcc-fmv-${key.replace(/[^A-Za-z0-9_-]/g, '_')}`, 'popup,width=800,height=520');
  if (win === null) return null;
  const doc = win.document;
  doc.head.replaceChildren(...[...document.querySelectorAll('link[rel="stylesheet"], style')].map((n) => doc.importNode(n, true)));
  doc.title = `emcc FMV: ${title}`; // after the head is filled: it holds the title element
  for (const a of [...document.documentElement.attributes]) {
    doc.documentElement.setAttribute(a.name, a.value);
  }
  doc.body.className = document.body.className;
  const container = doc.createElement('div');
  container.className = 'fmv-popout';
  doc.body.replaceChildren(container);
  return { win, container };
}

/**
 * Calls {@code onGone} once the pop-out is closed (its `pagehide`, or found closed), and closes the
 * pop-out when this window goes (its `pagehide`: closed or reloaded) or when the caller stops watching.
 */
export function watchPopOut(p: PopOut, onGone: () => void): () => void {
  let done = false;
  const gone = (): void => {
    if (done) return;
    done = true;
    onGone();
  };
  const timer = setInterval(() => {
    if (p.win.closed) gone();
  }, CLOSED_CHECK_MILLISECONDS);
  const closePopOut = (): void => {
    p.win.close();
  };
  p.win.addEventListener('pagehide', gone);
  window.addEventListener('pagehide', closePopOut);
  return () => {
    done = true;
    clearInterval(timer);
    p.win.removeEventListener('pagehide', gone);
    window.removeEventListener('pagehide', closePopOut);
    closePopOut();
  };
}

/**
 * The video in the pop-out: a copy of the window's playing video (`captureStream`), so the stream and
 * its player stay this window's (one stream request). Moving the playing element into the other
 * document would reset it and open the stream again (seen in Edge, 2026-11-24). The copy is taken again
 * whenever the window's player starts anew on its element.
 */
export function PopOutVideo(props: { readonly source: HTMLVideoElement | null; readonly children?: ReactNode }) {
  const { source } = props;
  const copy = useRef<HTMLVideoElement>(null);
  useEffect(() => {
    const element = copy.current;
    if (source === null || element === null) return undefined;
    const capture = (): void => {
      const s = (source as HTMLVideoElement & { captureStream?: () => MediaStream }).captureStream?.();
      if (s !== undefined) {
        element.srcObject = s;
        void Promise.resolve(element.play()).catch(() => undefined);
      }
    };
    capture();
    source.addEventListener('loadeddata', capture);
    return () => {
      source.removeEventListener('loadeddata', capture);
      element.srcObject = null;
    };
  }, [source]);
  return <video ref={copy} className="fmv-window-video" muted autoPlay playsInline />;
}
