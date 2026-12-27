import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { Chip, type ChipTone, type PluginContext } from '@emc2/plugin-sdk';
import { formatSize, type StreamInfo, type StreamState } from './model.ts';
import { canPlayH265, failure, useStreamPlayer } from './player.ts';

/** The state chip's tone, as the panel's row and the wall's tiles show it. */
export const STATE_TONES: Readonly<Record<StreamState, ChipTone>> = { live: 'ok', stale: 'warning', waiting: 'info', 'not-playable': 'error', stopped: 'neutral' };

/** The stream's classification, as its label says (brief section 6; ADR-0072 point 4). */
export function ClassificationChip(props: { readonly info: StreamInfo }) {
  const { info } = props;
  return <Chip tone="neutral" label={info.label === '' ? 'Unlabelled' : info.label} title="The stream's classification" />;
}

/**
 * One stream's picture, as the floating window, the video window and each wall tile show it (brief
 * sections 6 and 15): what the caller puts at the top (the classification line), why it does not play
 * when it does not, the live video (its own player, so its own viewer) and, with `foot`, the format,
 * the size and how far behind live it is. A row that cannot be played says why and opens nothing.
 */
export function StreamVideo(props: {
  readonly ctx: Pick<PluginContext, 'serverBase'>;
  readonly info: StreamInfo;
  /** The link has no row now: its last row, nothing played. */
  readonly gone?: boolean;
  /** What `gone` says; default "The stream has stopped.". */
  readonly goneText?: string;
  readonly head?: ReactNode;
  readonly foot?: boolean;
  readonly className?: string;
  readonly children?: ReactNode;
}) {
  const { ctx, info } = props;
  const gone = props.gone === true;
  const video = useRef<HTMLVideoElement | null>(null);
  // the element as state too: the player starts once it is there (a ref is not read while rendering)
  const [element, setElement] = useState<HTMLVideoElement | null>(null);
  const videoRef = useCallback((e: HTMLVideoElement | null) => {
    video.current = e;
    setElement(e);
  }, []);
  const unplayable = info.h265 && !canPlayH265();
  const stream = gone || unplayable ? undefined : info.stream;
  const { problem, delay } = useStreamPlayer(ctx, stream, element);

  // Closing ends its picture-in-picture too: the player stops with it, and a PiP left open would show
  // its last picture, frozen (the owner, M8 RC1). Only on close: a new stream on the same element keeps it.
  useEffect(() => {
    const e = video.current;
    return () => {
      if (e !== null && document.pictureInPictureElement === e) {
        void document.exitPictureInPicture().catch(() => undefined);
      }
    };
  }, []);

  const size = formatSize(info);
  const note = gone
    ? (props.goneText ?? failure(404).text)
    : unplayable
      ? 'This browser cannot play H.265.'
      : info.stream === undefined
        ? (info.message ?? 'This stream cannot be played.')
        : problem;
  return (
    <div className={props.className === undefined ? 'fmv-window' : `fmv-window ${props.className}`}>
      {props.head}
      {note !== null && (
        <p className="fmv-window-note" role="status">
          {note}
        </p>
      )}
      <div className="fmv-window-picture">
        <video ref={videoRef} className="fmv-window-video" muted autoPlay playsInline />
        {props.children}
      </div>
      {props.foot === true && (
        <div className="fmv-window-foot">
          <span>{info.format}</span>
          {size !== undefined && <span>{size}</span>}
          <span>{delay === null ? 'no delay measured' : `${delay.toFixed(1)} s behind live`}</span>
        </div>
      )}
    </div>
  );
}
