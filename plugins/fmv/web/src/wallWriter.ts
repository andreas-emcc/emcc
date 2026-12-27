/**
 * Writes the wall's user document (function 58): about 1 s after the last change, at once when the wall
 * closes, and again every 5 s after a write that failed, until one succeeds or a newer choice replaces it
 * (the owner, in PCA-fmv's session, 2026-12-20: with the browser's six connections taken by videos, a write
 * timed out and the choice was lost).
 */
import { WALL_SAVE_RETRY_MILLISECONDS, WALL_WRITE_MILLISECONDS, type WallChoice } from './wall.ts';

export class WallWriter {
  private pending: WallChoice | null = null;
  private timer: ReturnType<typeof setTimeout> | undefined = undefined;
  /** The number of the last write started: an older write's answer neither retries nor clears the problem. */
  private writes = 0;
  private closed = false;

  /**
   * @param put writes the document
   * @param report the problem of the last write, or `null` once one succeeded
   */
  constructor(
    private readonly put: (choice: WallChoice) => Promise<unknown>,
    private readonly report: (problem: string | null) => void,
  ) {}

  /** Writes `choice` after `delay`, in place of any choice still waiting. */
  schedule(choice: WallChoice, delay: number = WALL_WRITE_MILLISECONDS): void {
    this.pending = choice;
    if (this.timer !== undefined) clearTimeout(this.timer);
    this.timer = setTimeout(() => {
      this.flush();
    }, delay);
  }

  /** Writes the waiting choice now, if there is one. */
  flush(): void {
    if (this.timer !== undefined) clearTimeout(this.timer);
    this.timer = undefined;
    const choice = this.pending;
    this.pending = null;
    if (choice !== null) this.write(choice);
  }

  /** The wall is open: a failed write is tried again. */
  open(): void {
    this.closed = false;
  }

  /** The wall closes: the waiting choice is written now, and nothing is tried again or reported after. */
  close(): void {
    this.flush();
    this.closed = true;
  }

  private write(choice: WallChoice): void {
    const n = ++this.writes;
    this.put(choice).then(
      () => {
        if (!this.closed && n === this.writes) this.report(null);
      },
      (e: unknown) => {
        if (this.closed || n !== this.writes || this.pending !== null) return; // a newer choice is on its way
        this.report(e instanceof Error ? e.message : String(e));
        this.schedule(choice, WALL_SAVE_RETRY_MILLISECONDS);
      },
    );
  }
}
