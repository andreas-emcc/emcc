import { useState } from 'react';
import { ExternalLink } from 'lucide-react';
import { FloatingWindow, IconButton, type PluginContext } from '@emc2/plugin-sdk';
import type { StreamInfo } from './model.ts';
import { canPlayH265 } from './player.ts';
import { ClassificationChip, StreamVideo } from './StreamVideo.tsx';
import { BLOCKED_TEXT, VIDEO_VIEW, videoWindowKey } from './wall.ts';

export { canPlayH265, DECODER_RETRY_MILLISECONDS, failure, RETRY_MILLISECONDS, STALL_MILLISECONDS } from './player.ts';

/**
 * Opens the video window of a link (brief section 15, function 56): the view `video`, keyed by the
 * link, so a second Pop out of the same link brings the open window to the front. Resolves to the
 * shell's result, or `'blocked'` where the shell has no windows.
 */
export async function popOut(ctx: Pick<PluginContext, 'windows'>, info: StreamInfo): Promise<'opened' | 'focused' | 'blocked'> {
  if (ctx.windows === undefined) return 'blocked';
  return ctx.windows.open(VIDEO_VIEW, { key: videoWindowKey(info.link), params: { link: info.link }, title: info.title });
}

/**
 * The floating window of one stream (brief section 6; CR-0044 E3): its classification, the live video
 * and a footer. A response that ends, or fails, is tried again (`useStreamPlayer`). Closing the window
 * stops the player and frees the viewer.
 *
 * <p>**Pop out** (M12's F3, function 56, in place of M10's pop-out) opens the stream's video window,
 * a page of its own with its own player; on `'opened'` or `'focused'` this window closes (V7), on
 * `'blocked'` it stays and says so.
 */
export function VideoWindow(props: {
  readonly ctx: Pick<PluginContext, 'serverBase' | 'windows'>;
  readonly info: StreamInfo;
  /** The link has no row now (it was removed, or restarted with a new id): its last row, nothing played. */
  readonly gone?: boolean;
  readonly onClose: () => void;
}) {
  const { ctx, info, onClose } = props;
  const gone = props.gone === true;
  const [blocked, setBlocked] = useState(false);
  const playing = !gone && info.stream !== undefined && !(info.h265 && !canPlayH265());
  const canPopOut = ctx.windows !== undefined;
  const onPopOut = (): void => {
    void popOut(ctx, info).then((result) => {
      if (result === 'blocked') {
        setBlocked(true);
      } else {
        onClose();
      }
    });
  };
  return (
    <FloatingWindow open title={info.title} onClose={onClose} defaultSize={{ width: 640, height: 420 }}>
      <StreamVideo
        ctx={ctx}
        info={info}
        gone={gone}
        foot
        head={
          <>
            <div className="fmv-window-label">
              <ClassificationChip info={info} />
              <IconButton
                icon={ExternalLink}
                label="Pop out"
                title={canPopOut ? 'Pop out: the video in a window of its own' : 'This browser cannot open the video in a window of its own'}
                disabled={!playing || !canPopOut}
                onClick={onPopOut}
              />
            </div>
            {blocked && (
              <p className="fmv-window-note" role="alert">
                {BLOCKED_TEXT}
              </p>
            )}
          </>
        }
      />
    </FloatingWindow>
  );
}
