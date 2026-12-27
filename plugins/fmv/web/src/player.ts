import { useEffect, useState } from 'react';
import mpegts from 'mpegts.js';
import { streamUrl, type PluginContext } from '@emc2/plugin-sdk';

/** How long a player waits before it opens the stream again (brief section 6). */
export const RETRY_MILLISECONDS = 2000;

/** How long a player that lost its decoder waits when the new player fails at once too: the stream has a start point every fraction of a second. */
export const DECODER_RETRY_MILLISECONDS = 500;

/**
 * A player that has played and then shows no new time for this long is rebuilt. A jump back of the stream's
 * timestamps (the loop of a replay; a source that restarts its clock) leaves mpegts.js's timeline in the
 * far future and the video frozen, with no error to tell of it.
 */
export const STALL_MILLISECONDS = 6000;

/** The longest `Retry-After` a player waits (the brief's V7). */
export const RETRY_AFTER_MAX_SECONDS = 60;

/** mpegts.js's error type for a failed media element or source buffer (`ErrorTypes.MEDIA_ERROR`). */
const MEDIA_ERROR = 'MediaError';

const H265_TYPE = 'video/mp4; codecs="hvc1.1.6.L93.B0"';

/** Whether this browser can decode H.265 (ADR-0057 point 7): never converted, played only where it is. */
export function canPlayH265(): boolean {
  const source = (globalThis as { MediaSource?: { isTypeSupported(type: string): boolean } }).MediaSource;
  return source !== undefined && source.isTypeSupported(H265_TYPE);
}

/**
 * The seconds a `503`'s `Retry-After` asks for (brief section 15, function 57): a whole number of
 * seconds, at least 1 and at most 60; a missing, malformed or HTTP-date value gives 2 s.
 */
export function retryAfterSeconds(header: string | null | undefined): number {
  const value = header?.trim() ?? '';
  if (!/^\d{1,9}$/.test(value)) return RETRY_MILLISECONDS / 1000;
  return Math.min(RETRY_AFTER_MAX_SECONDS, Math.max(1, Number(value)));
}

/**
 * What a player says for a failed or ended stream, whether it tries again, and after how long. The
 * same for the floating window, the video window and the wall's tiles (brief section 15, function 57;
 * the owner, 2026-12-20, in PCA-fmv's session): a `503` says "Server busy" and waits its `Retry-After`.
 */
export function failure(status: number | undefined, retryAfter?: number): { readonly text: string; readonly retry: boolean; readonly after: number } {
  switch (status) {
    case 503:
      return { text: 'Server busy', retry: true, after: (retryAfter ?? RETRY_MILLISECONDS / 1000) * 1000 };
    case 403:
      return { text: 'You may not watch this stream.', retry: false, after: 0 };
    case 404:
      return { text: 'The stream has stopped.', retry: true, after: RETRY_MILLISECONDS };
    default:
      return { text: 'The video stopped. Trying again.', retry: true, after: RETRY_MILLISECONDS };
  }
}

/** mpegts.js's loader states (`LoaderStatus`), which it does not export. */
const IDLE = 0;
const CONNECTING = 1;
const BUFFERING = 2;
const ERROR = 3;
const COMPLETE = 4;

type LoaderCallback<A extends unknown[]> = ((...args: A) => void) | null;

/** The error info a {@link StreamLoader} gives for a response that is not 2xx: mpegts.js passes it to its `ERROR` event as it is. */
export interface StreamLoaderError {
  readonly code: number;
  readonly msg: string;
  /** For a `503`: its `Retry-After`, as {@link retryAfterSeconds} reads it. */
  readonly retryAfter?: number;
}

/**
 * mpegts.js's fetch loader, cut down to a live stream from the emcc server, that also reads a `503`'s
 * `Retry-After` (mpegts.js's own loader gives only the status): its error info carries the seconds, and
 * mpegts.js passes that object to its `ERROR` event unchanged. Same origin, the session's cookie, one
 * `GET`, no range. Given as mpegts.js's `customLoader`, which mpegts.js makes with `new` (its seek
 * handler and config are not needed).
 */
export class StreamLoader {
  _status = IDLE;
  readonly _needStash = true;
  private abortController: AbortController | null = null;
  private aborted = false;
  private received = 0;
  onContentLengthKnown: LoaderCallback<[number]> = null;
  onURLRedirect: LoaderCallback<[string]> = null;
  onDataArrival: LoaderCallback<[ArrayBuffer, number, number]> = null;
  onError: LoaderCallback<[string, StreamLoaderError]> = null;
  onComplete: LoaderCallback<[number, number]> = null;

  get type(): string {
    return 'fmv-stream-loader';
  }

  get status(): number {
    return this._status;
  }

  get needStashBuffer(): boolean {
    return this._needStash;
  }

  isWorking(): boolean {
    return this._status === CONNECTING || this._status === BUFFERING;
  }

  open(dataSource: { readonly url: string }, range: { readonly from: number }): void {
    this.aborted = false;
    this.received = 0;
    this.abortController = new AbortController();
    this._status = CONNECTING;
    const from = range.from;
    globalThis
      .fetch(dataSource.url, { method: 'GET', credentials: 'same-origin', cache: 'no-store', signal: this.abortController.signal })
      .then(async (response) => {
        if (this.aborted) {
          this._status = IDLE;
          void response.body?.cancel().catch(() => undefined);
          return;
        }
        if (!response.ok || response.body === null) {
          this._status = ERROR;
          const error: StreamLoaderError =
            response.status === 503
              ? { code: 503, msg: response.statusText, retryAfter: retryAfterSeconds(response.headers.get('Retry-After')) }
              : { code: response.status, msg: response.statusText };
          this.onError?.('HttpStatusCodeInvalid', error);
          return;
        }
        this._status = BUFFERING;
        const reader = response.body.getReader();
        for (;;) {
          const { done, value } = await reader.read();
          if (this.wasAborted()) {
            this._status = COMPLETE;
            void reader.cancel().catch(() => undefined);
            return;
          }
          if (done) {
            this._status = COMPLETE;
            this.onComplete?.(from, from + this.received - 1);
            return;
          }
          const chunk = value.byteOffset === 0 && value.byteLength === value.buffer.byteLength ? value.buffer : value.buffer.slice(value.byteOffset, value.byteOffset + value.byteLength);
          const start = from + this.received;
          this.received += chunk.byteLength;
          this.onDataArrival?.(chunk, start, this.received);
        }
      })
      .catch((e: unknown) => {
        if (this.aborted) return;
        this._status = ERROR;
        this.onError?.('Exception', { code: -1, msg: e instanceof Error ? e.message : String(e) });
      });
  }

  /** Whether `abort` was called: read after an `await`, where it may have changed. */
  private wasAborted(): boolean {
    return this.aborted;
  }

  abort(): void {
    this.aborted = true;
    try {
      this.abortController?.abort();
    } catch {
      // nothing to stop
    }
  }

  destroy(): void {
    if (this.isWorking()) this.abort();
    this._status = IDLE;
    this.onContentLengthKnown = null;
    this.onURLRedirect = null;
    this.onDataArrival = null;
    this.onError = null;
    this.onComplete = null;
  }
}

/** What a player shows beside its video. */
export interface PlayerState {
  /** Why the video does not play now, or `null` while it plays. */
  readonly problem: string | null;
  /** Seconds behind live, or `null` when not measured. */
  readonly delay: number | null;
}

/**
 * Plays one stream into a video element (brief sections 6 and 15): mpegts.js with the stash buffer off
 * and latency chasing on (S9: about 0.1 s ahead), its own `GET /stream/<name>`, so one viewer of ECore's
 * stream hub. A response that ends or fails is tried again with the player's own browser timer: every
 * 2 s, a `503` after its `Retry-After`, a `403` never. Stopping (unmounting, or `stream` changing) stops
 * the player and frees the viewer.
 *
 * <p>A browser's decoder gives up on a damaged frame (the media element's error, code 3; the ESA's sample
 * has such frames, and Edge stops on them even when it plays the stretch from a plain MP4). The player
 * then makes a new mpegts.js player on the same element at once and lands on the stream's next start
 * point; only if that fails again within 2 s does it wait 0.5 s. A video that has played and then stands
 * still for 6 s (a jump back of the stream's timestamps freezes mpegts.js without an error) gets a new
 * player the same way.
 */
export function useStreamPlayer(ctx: Pick<PluginContext, 'serverBase'>, stream: string | undefined, element: HTMLVideoElement | null): PlayerState {
  const [problem, setProblem] = useState<string | null>(null);
  const [delay, setDelay] = useState<number | null>(null);

  useEffect(() => {
    if (stream === undefined || element === null || !mpegts.isSupported()) return undefined;
    let player: mpegts.Player | undefined;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let closed = false;
    let startedAt = Date.now();

    const deferred = new Set<ReturnType<typeof setTimeout>>();
    // mpegts.js emits its events from inside its own code, and `destroy()` empties that code's fields: a player
    // destroyed in its own handler goes on to throw ("reading 'emit'", "reading 'notifyBufferedPositionChanged'").
    // So an event's answer waits for the next turn of the event loop.
    const later = (answer: () => void): void => {
      deferred.add(
        setTimeout(() => {
          answer();
        }, 0),
      );
    };

    const stop = (): void => {
      if (player !== undefined) {
        player.destroy();
        player = undefined;
      }
    };
    const fail = (status: number | undefined, retryAfter: number | undefined): void => {
      if (closed || player === undefined) return;
      stop();
      const f = failure(status, retryAfter);
      setProblem(f.text);
      if (f.retry) timer = setTimeout(open, f.after);
    };
    // The decoder gave up, or the video froze: a new player on the same element (which loads its new source
    // afresh), at once if this one had played for a while.
    const recover = (): void => {
      if (closed || player === undefined) return;
      stop();
      const played = Date.now() - startedAt >= RETRY_MILLISECONDS;
      if (!played) setProblem(failure(undefined).text);
      timer = setTimeout(open, played ? 0 : DECODER_RETRY_MILLISECONDS);
    };
    function open(): void {
      if (closed || element === null || stream === undefined) return;
      startedAt = Date.now();
      const p = mpegts.createPlayer(
        { type: 'mpegts', isLive: true, url: streamUrl(ctx, stream) },
        {
          enableStashBuffer: false,
          liveBufferLatencyChasing: true,
          liveSync: true,
          liveBufferLatencyMaxLatency: 1.5,
          liveBufferLatencyMinRemain: 0.3,
          customLoader: StreamLoader as unknown as NonNullable<mpegts.Config['customLoader']>,
        },
      );
      player = p;
      p.on(mpegts.Events.ERROR, (type: string, _detail: string, details: Partial<StreamLoaderError> | undefined) => {
        later(
          type === MEDIA_ERROR
            ? recover
            : () => {
                fail(details?.code, details?.retryAfter);
              },
        );
      });
      p.on(mpegts.Events.LOADING_COMPLETE, () => {
        later(() => {
          fail(undefined, undefined); // the response ended: the link restarted, or the stream closed
        });
      });
      p.on(mpegts.Events.MEDIA_INFO, () => {
        setProblem(null);
      });
      p.attachMediaElement(element);
      p.load();
      void Promise.resolve(p.play()).catch(() => undefined); // autoplay refused: the user presses play
    }

    const onElementError = (): void => {
      later(recover);
    };
    element.addEventListener('error', onElementError);
    open();
    let lastTime = 0;
    let lastProgress = Date.now();
    const delayTimer = setInterval(() => {
      const time = element.currentTime;
      if (time !== lastTime) {
        lastTime = time;
        lastProgress = Date.now();
        setProblem(null); // it plays: mpegts.js does not always say so with its media info (a new stream on the same element)
      } else if (time > 0 && !element.paused && Date.now() - lastProgress >= STALL_MILLISECONDS) {
        lastProgress = Date.now();
        recover(); // played, and stands still: the timeline broke
      }
      // A position past the buffer's end (a player opened again after a stall, with nothing new yet) is no delay.
      const ranges = element.buffered;
      const behind = ranges.length > 0 ? ranges.end(ranges.length - 1) - element.currentTime : null;
      setDelay(behind !== null && behind >= 0 ? behind : null);
    }, 1000);
    return () => {
      closed = true;
      if (timer !== undefined) clearTimeout(timer);
      clearInterval(delayTimer);
      element.removeEventListener('error', onElementError);
      deferred.forEach(clearTimeout);
      stop();
      setProblem(null);
      setDelay(null);
    };
  }, [ctx, stream, element]);

  return { problem, delay };
}
