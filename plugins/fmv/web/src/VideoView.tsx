import { useEffect, useRef } from 'react';
import type { PluginContext, WindowViewProps } from '@emc2/plugin-sdk';
import { useStore, type Store, type StreamsState } from './store.ts';
import { ClassificationChip, StreamVideo } from './StreamVideo.tsx';
import { NO_RIGHT_TEXT, NOT_IN_LIST_TEXT, WATCH } from './wall.ts';

/**
 * The link a window's parameters name, or `null` (brief section 15, function 55): the parameters are
 * untrusted input, so only `link`, a string of 1 to 256 characters, is read; a stream name, a URL, a host
 * or a user is never taken from them (ADR-0030, ADR-0072 point 2).
 */
export function linkParam(params: WindowViewProps['params']): string | null {
  const link = params['link'];
  return typeof link === 'string' && link.length >= 1 && link.length <= 256 ? link : null;
}

/** A view's text alone: no right, an unknown link, or a list that cannot be read. */
export function ViewMessage(props: { readonly text: string }) {
  return (
    <div className="fmv-view fmv-view-message">
      <p className="fmv-window-note" role="status">
        {props.text}
      </p>
    </div>
  );
}

/**
 * The video window (view `video`; brief section 15, function 56; ADR-0072 point 3): one stream filling
 * the window, with its classification at the top, its own player (so one viewer of its own), the retries
 * and the footer. The stream's name comes from `GET /streams`' row for the link the parameter names, read
 * every 2 s while the window is open: a link not in the list says so and keeps reading (a link that comes
 * back plays). Its title is the stream's. Without `plugin.fmv.view` it says so and reads nothing.
 */
export function VideoView(props: WindowViewProps & { readonly ctx: Pick<PluginContext, 'serverBase' | 'user'>; readonly streams: Store<StreamsState> }) {
  const link = linkParam(props.params);
  const allowed = props.ctx.user.has(WATCH);
  if (!allowed) return <ViewMessage text={NO_RIGHT_TEXT} />;
  if (link === null) return <ViewMessage text={NOT_IN_LIST_TEXT} />;
  return <VideoOfLink {...props} link={link} />;
}

function VideoOfLink(props: WindowViewProps & { readonly ctx: Pick<PluginContext, 'serverBase'>; readonly streams: Store<StreamsState>; readonly link: string }) {
  const state = useStore(props.streams);
  const info = state.streams?.find((s) => s.link === props.link);
  const title = info?.title;
  const shownTitle = useRef<string | null>(null);
  useEffect(() => {
    if (title !== undefined && title !== shownTitle.current) {
      shownTitle.current = title;
      props.setTitle(title);
    }
  }, [props, title]);
  if (info === undefined) {
    if (state.streams === null) return <ViewMessage text={state.error === null ? 'Reading the list of streams…' : `The list of streams could not be read: ${state.error}`} />;
    return <ViewMessage text={NOT_IN_LIST_TEXT} />;
  }
  return (
    <div className="fmv-view">
      <StreamVideo
        ctx={props.ctx}
        info={info}
        foot
        head={
          <div className="fmv-window-label">
            <ClassificationChip info={info} />
          </div>
        }
      />
    </div>
  );
}
