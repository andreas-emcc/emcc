import { useCallback, useEffect, useRef, useState } from 'react';
import { ExternalLink, LayoutGrid, LayoutPanelLeft, ListVideo } from 'lucide-react';
import { Button, Checkbox, Chip, IconButton, Notice, Popover, Select, type PluginContext, type WindowViewProps } from '@emc2/plugin-sdk';
import { STATE_LABELS, type StreamInfo } from './model.ts';
import { useStore, type Store, type StreamsState } from './store.ts';
import { ClassificationChip, STATE_TONES, StreamVideo } from './StreamVideo.tsx';
import { popOut } from './VideoWindow.tsx';
import { ViewMessage } from './VideoView.tsx';
import { WallWriter } from './wallWriter.ts';
import {
  BLOCKED_TEXT,
  EMPTY_WALL,
  EMPTY_WALL_TEXT,
  focusOf,
  layoutFor,
  layoutLabel,
  layoutsFor,
  layoutValue,
  matched,
  NO_RIGHT_TEXT,
  normalized,
  NOT_IN_LIST_TEXT,
  ordered,
  parseLayoutValue,
  parseWallDocument,
  trimmed,
  WALL_DOCUMENT,
  wallDocument,
  wallMax,
  WATCH,
  type WallChoice,
  type WallMode,
  type WallVideo,
} from './wall.ts';

type WallContext = Pick<PluginContext, 'serverBase' | 'user' | 'settings' | 'onSettingsChange' | 'userDocuments' | 'windows'>;

function reason(e: unknown): string {
  return e instanceof Error ? e.message : String(e);
}

/** Whether the window is wider than tall, kept up to date: Teams' strip is at the right then, else at the bottom (V7). */
function useWide(): boolean {
  const [wide, setWide] = useState(() => window.innerWidth >= window.innerHeight);
  useEffect(() => {
    const onResize = (): void => {
      setWide(window.innerWidth >= window.innerHeight);
    };
    window.addEventListener('resize', onResize);
    return () => {
      window.removeEventListener('resize', onResize);
    };
  }, []);
  return wide;
}

/**
 * The wall (view `wall`; brief section 15, functions 57 to 61; ADR-0072 points 4 to 7): up to
 * `wallMaxVideos` streams at once, in a grid or as Teams (one large, the others as miniatures), each its
 * own player and viewer. The choice is the user's, kept in the user document `wall`. Without
 * `plugin.fmv.view` it says so and reads nothing.
 */
export function WallView(props: WindowViewProps & { readonly ctx: WallContext; readonly streams: Store<StreamsState> }) {
  if (!props.ctx.user.has(WATCH)) return <ViewMessage text={NO_RIGHT_TEXT} />;
  return <Wall ctx={props.ctx} streams={props.streams} />;
}

function Wall(props: { readonly ctx: WallContext; readonly streams: Store<StreamsState> }) {
  const { ctx } = props;
  const state = useStore(props.streams);
  const list = state.streams;
  const [max, setMax] = useState(() => wallMax(ctx.settings));
  const [choice, setChoice] = useState<WallChoice | null>(null); // null until the document is read
  const [readProblem, setReadProblem] = useState<string | null>(null);
  const [saveProblem, setSaveProblem] = useState<string | null>(null);
  const [blocked, setBlocked] = useState(false);
  const [videosOpen, setVideosOpen] = useState(false);
  const wide = useWide();
  // What the callbacks below read: the choice as last set, and the limit
  const current = useRef<WallChoice | null>(null);
  const limit = useRef(max);

  // The document, written about 1 s after the last change (function 58), at once when the wall closes,
  // and again every 5 s while a write fails.
  const [writer] = useState(() => new WallWriter((c) => ctx.userDocuments.put(WALL_DOCUMENT, wallDocument(c)), setSaveProblem));
  const schedule = useCallback(
    (c: WallChoice) => {
      writer.schedule(c);
    },
    [writer],
  );
  useEffect(() => {
    writer.open();
    const flush = (): void => {
      writer.flush();
    };
    window.addEventListener('pagehide', flush);
    return () => {
      window.removeEventListener('pagehide', flush);
      writer.close();
    };
  }, [writer]);

  const { streams } = props;
  /**
   * The choice as the limit and the list have it: the limit lowered since (the first ones stay, function
   * 58), a link back under a new id (matched by name), a layout that no longer fits ("Auto"). Written so
   * when that changed it. Called when the document is read, the settings change and the list is read.
   */
  const reconcile = useCallback(
    (base: WallChoice) => {
      let next = normalized(trimmed(base, limit.current));
      const l = streams.get().streams;
      if (l !== null) next = matched(next, l);
      if (next === current.current) return;
      current.current = next;
      setChoice(next);
      if (next !== base) schedule(next);
    },
    [streams, schedule],
  );

  // A change of the limit reaches the open wall at once (function 61).
  useEffect(
    () =>
      ctx.onSettingsChange((settings) => {
        limit.current = wallMax(settings);
        setMax(limit.current);
        if (current.current !== null) reconcile(current.current);
      }),
    [ctx, reconcile],
  );

  // Each new list: a video whose link came back under a new id takes it.
  useEffect(
    () =>
      streams.subscribe(() => {
        if (current.current !== null) reconcile(current.current);
      }),
    [streams, reconcile],
  );

  // Read when the wall opens; one of another shape is dropped and replaced at the next change (V5).
  // The names are listed first and only a document that exists is read, as the bookmarks and the
  // shell's setups do: a user's first wall would otherwise ask for one that answers 404, which the
  // browser logs as an error (the ITA's M12 T3).
  useEffect(() => {
    let live = true;
    const docs = ctx.userDocuments;
    docs.list().then((names) => (names.includes(WALL_DOCUMENT) ? docs.get(WALL_DOCUMENT) : null)).then(
      (value) => {
        if (live) reconcile(parseWallDocument(value) ?? EMPTY_WALL);
      },
      (e: unknown) => {
        if (!live) return;
        setReadProblem(reason(e));
        reconcile(EMPTY_WALL);
      },
    );
    return () => {
      live = false;
    };
  }, [ctx, reconcile]);

  if (choice === null) return <ViewMessage text={readProblem ?? 'Reading the wall…'} />;

  const change = (next: WallChoice): void => {
    const c = normalized({ ...next, videos: ordered(next.videos, list) });
    current.current = c;
    setChoice(c);
    schedule(c);
  };
  const videos = ordered(choice.videos, list);
  const n = videos.length;
  const rowOf = (link: string): StreamInfo | undefined => list?.find((s) => s.link === link);
  const toggle = (video: WallVideo, on: boolean): void => {
    if (on && (n >= max || videos.some((v) => v.link === video.link))) return;
    change({ ...choice, videos: on ? [...videos, video] : videos.filter((v) => v.link !== video.link) });
  };
  const onPopOut = (info: StreamInfo): void => {
    void popOut(ctx, info).then((result) => {
      setBlocked(result === 'blocked');
    });
  };

  // The popover's rows: the list's, then the wall's videos that are not in it, so they can be unchecked.
  const missing = videos.filter((v) => rowOf(v.link) === undefined);
  const limitTitle = `At most ${max.toString()} videos on a wall (Settings › FMV)`;

  const focus = focusOf(choice);
  const teams = choice.mode === 'teams';
  const layout = layoutFor(choice.layout, n);
  const minis = videos.filter((v) => v.link !== focus);
  // Each tile keeps its place in the page (one parent, by link): a change of mode or focus moves it by its grid cell, so its player plays on.
  const tilesClass = teams
    ? minis.length === 0
      ? 'fmv-wall-tiles fmv-wall-teams'
      : `fmv-wall-tiles fmv-wall-teams ${wide ? 'fmv-wall-strip-right' : 'fmv-wall-strip-bottom'} fmv-wall-minis-${minis.length.toString()}`
    : `fmv-wall-tiles fmv-wall-grid fmv-wall-cols-${layout.columns.toString()} fmv-wall-rows-${layout.rows.toString()}`;
  const setMode = (mode: WallMode): void => {
    if (mode !== choice.mode) change({ ...choice, mode });
  };

  return (
    <div className="fmv-view fmv-wall">
      <div className="fmv-wall-toolbar" role="toolbar" aria-label="Wall">
        <div className="fmv-wall-videos">
          <Button icon={ListVideo} hasPopup="dialog" expanded={videosOpen} onClick={() => {
              setVideosOpen(!videosOpen);
            }}>
            {`Videos (${n.toString()} of ${max.toString()})`}
          </Button>
          <Popover open={videosOpen} label="Videos on the wall" onClose={() => {
              setVideosOpen(false);
            }}>
            <div className="fmv-wall-choices">
              {list !== null && list.length === 0 && missing.length === 0 && <p className="fmv-empty">No FMV streams.</p>}
              {(list ?? []).map((row) => {
                const on = videos.some((v) => v.link === row.link);
                const disabled = !on && n >= max;
                return (
                  <div className="fmv-wall-choice" key={row.link} title={disabled ? limitTitle : undefined}>
                    <Checkbox label={row.title} checked={on} disabled={disabled} onChange={(checked) => {
                        toggle({ link: row.link, name: row.name }, checked);
                      }} />
                    {row.name !== row.title && <span className="fmv-row-link">{row.name}</span>}
                    <Chip tone={STATE_TONES[row.state]} label={STATE_LABELS[row.state]} />
                  </div>
                );
              })}
              {missing.map((v) => (
                <div className="fmv-wall-choice" key={v.link}>
                  <Checkbox label={v.name} checked onChange={(checked) => {
                      toggle(v, checked);
                    }} />
                  <span className="fmv-row-message">{NOT_IN_LIST_TEXT}</span>
                </div>
              ))}
            </div>
          </Popover>
        </div>
        <div className="fmv-wall-modes" role="group" aria-label="Mode">
          <IconButton icon={LayoutGrid} label="Grid" pressed={!teams} onClick={() => {
              setMode('grid');
            }} />
          <IconButton icon={LayoutPanelLeft} label="Teams" pressed={teams} onClick={() => {
              setMode('teams');
            }} />
        </div>
        {!teams && (
          <Select
            label="Layout"
            value={layoutValue(choice.layout === 'auto' ? 'auto' : layout)}
            options={[{ value: 'auto', label: 'Auto' }, ...layoutsFor(n).map((l) => ({ value: layoutValue(l), label: layoutLabel(l) }))]}
            onChange={(value) => {
              change({ ...choice, layout: parseLayoutValue(value) });
            }}
          />
        )}
      </div>
      {blocked && <Notice severity="warning">{BLOCKED_TEXT}</Notice>}
      {state.error !== null && <Notice severity="warning">The list of streams could not be read: {state.error}</Notice>}
      {readProblem !== null && <Notice severity="warning">The wall&apos;s choices could not be read: {readProblem}</Notice>}
      {saveProblem !== null && <Notice severity="warning">The wall&apos;s choices could not be saved: {saveProblem}</Notice>}
      {n === 0 ? (
        <p className="fmv-empty fmv-wall-empty">{EMPTY_WALL_TEXT}</p>
      ) : (
        <div className={tilesClass} data-layout={teams ? undefined : layoutValue(layout)}>
          {videos.map((v) => (
            <WallTile
              key={v.link}
              ctx={ctx}
              video={v}
              info={rowOf(v.link)}
              miniature={teams && v.link !== focus}
              focus={teams && v.link === focus}
              onPick={() => {
                change({ ...choice, focus: v.link });
              }}
              onPopOut={onPopOut}
            />
          ))}
        </div>
      )}
    </div>
  );
}

/**
 * One tile (function 57): the stream's title, its state chip and its classification, a Pop out, and the
 * picture with its own player. A link that leaves the list keeps its tile and its place, and says so. A
 * miniature in Teams is a button over its picture that makes it the focus (a click, Enter or Space).
 */
function WallTile(props: {
  readonly ctx: WallContext;
  readonly video: WallVideo;
  readonly info: StreamInfo | undefined;
  readonly miniature: boolean;
  readonly focus: boolean;
  readonly onPick: () => void;
  readonly onPopOut: (info: StreamInfo) => void;
}) {
  const { ctx, video, info } = props;
  const title = info?.title ?? video.name;
  const head = (
    <div className="fmv-wall-tile-head">
      <div className="fmv-wall-tile-title">
        <span className="fmv-row-title">{title}</span>
        {info !== undefined && <Chip tone={STATE_TONES[info.state]} label={STATE_LABELS[info.state]} />}
        <IconButton
          icon={ExternalLink}
          label="Pop out"
          title={ctx.windows === undefined ? 'This browser cannot open the video in a window of its own' : `Pop out: ${title} in a window of its own`}
          disabled={info === undefined || ctx.windows === undefined}
          onClick={() => {
            if (info !== undefined) props.onPopOut(info);
          }}
        />
      </div>
      {info !== undefined && (
        <div className="fmv-window-label">
          <ClassificationChip info={info} />
        </div>
      )}
    </div>
  );
  const className = `fmv-wall-tile${props.miniature ? ' fmv-wall-mini' : ''}${props.focus ? ' fmv-wall-focus' : ''}`;
  return (
    <section className={className} aria-label={title} data-link={video.link}>
      {info === undefined ? (
        <div className="fmv-window">
          {head}
          <p className="fmv-window-note" role="status">
            {NOT_IN_LIST_TEXT}
          </p>
        </div>
      ) : (
        <StreamVideo ctx={ctx} info={info} head={head}>
          {props.miniature && <button type="button" className="fmv-wall-pick" aria-label={`Show ${title} large`} title={`Show ${title} large`} onClick={props.onPick} />}
        </StreamVideo>
      )}
    </section>
  );
}
