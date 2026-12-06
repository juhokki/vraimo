import { useCallback, useEffect, useRef, useState, type CSSProperties, type ReactNode } from "react";
import { Link } from "react-router";
import { formatClock } from "../format";
import { usePlayback } from "../usePlayback";
import BackLink from "./BackLink";
import ChannelLogo from "./ChannelLogo";

const HIDE_MS = 3000;
const SKIP_SECONDS = 10;

interface Props {
  title: string;
  /** Channel logo next to the title; omit for none. */
  logo?: string | null;
  backTo: string;
  /** "channels", "recordings"…: the back button reads "Back to ‹label›". */
  backLabel: string;
  /** Line at the top of the video, e.g. the programme on now. */
  subtitle?: ReactNode;
  /** Extra item at the top of the video, e.g. the "Also watched" pill. */
  topExtra?: ReactNode;
  /** Shown under the header, e.g. an error loading the channel. */
  notice?: ReactNode;
  /** The playing video, so the controls can drive it; null while nothing plays (only the actions show). */
  video: HTMLVideoElement | null;
  /** Live stream: a "Live" badge instead of a seek bar. */
  live?: boolean;
  /** Seek bar, ±10 s buttons and time (recordings). */
  seekable?: boolean;
  /** Replaces plain play/pause, e.g. live TV releases the stream on pause (spec CHD-19). */
  onTogglePlay?: () => void;
  /** Buttons on the right of the control bar (Audio & subtitles, Record, Info). */
  actions?: ReactNode;
  /** The video player, or what to show in its place (preview, notices, prompts). */
  children: ReactNode;
}

const ICONS = {
  play: "M8 5.5v13l11-6.5z",
  pause: "M7 5h3.5v14H7zM13.5 5H17v14h-3.5z",
  volume: "M4 9h4l5-4v14l-5-4H4zM16 9a4 4 0 0 1 0 6M18.5 6.5a8 8 0 0 1 0 11",
  muted: "M4 9h4l5-4v14l-5-4H4zM16 9.5l5 5M21 9.5l-5 5",
  enterFs: "M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5",
  exitFs: "M9 4v5H4M15 4v5h5M15 20v-5h5M9 20v-5H4",
  back: "M11 6L5 12l6 6M5 12h14",
  rewind: "M4 5v5h5M4.6 10a8 8 0 1 1 1.3 6",
  forward: "M20 5v5h-5M19.4 10a8 8 0 1 0-1.3 6",
};

function Icon({ d, filled }: { d: string; filled?: boolean }) {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true" className={filled ? "filled" : undefined}>
      <path d={d} />
    </svg>
  );
}

/**
 * Player page (spec PC-01…): a header with back and title, and below it the video filling the rest of the
 * window, with custom controls that hide while playing.
 */
export default function PlayerShell({
  title,
  logo,
  backTo,
  backLabel,
  subtitle,
  topExtra,
  notice,
  video,
  live = false,
  seekable = false,
  onTogglePlay,
  actions,
  children,
}: Props) {
  const areaRef = useRef<HTMLDivElement>(null);
  const playback = usePlayback(video);
  const [visible, setVisible] = useState(true);
  const [fullscreen, setFullscreen] = useState(false);
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const hovering = useRef(false);
  const dragging = useRef(false);
  const lastPointer = useRef("mouse");
  const canHide = !!video && !playback.paused;
  // Live stream playing: a "Live" badge leads the top bar, before the programme on now.
  const liveBadge = live && !!video && !playback.paused;
  const togglePlay = onTogglePlay ?? playback.toggle;

  // Show the controls, and hide them again after a while unless the pointer is on them or dragging.
  const poke = useCallback(() => {
    setVisible(true);
    clearTimeout(timer.current);
    const hide = () => {
      if (hovering.current || dragging.current) timer.current = setTimeout(hide, HIDE_MS);
      else setVisible(false);
    };
    timer.current = setTimeout(hide, HIDE_MS);
  }, []);

  useEffect(() => {
    if (canHide) poke();
    else {
      clearTimeout(timer.current);
      setVisible(true);
    }
  }, [canHide, poke]);
  useEffect(() => () => clearTimeout(timer.current), []);

  useEffect(() => {
    const onChange = () => setFullscreen(!!areaRef.current && document.fullscreenElement === areaRef.current);
    document.addEventListener("fullscreenchange", onChange);
    return () => document.removeEventListener("fullscreenchange", onChange);
  }, []);

  const toggleFullscreen = useCallback(() => {
    if (document.fullscreenElement) void document.exitFullscreen().catch(() => {});
    else void areaRef.current?.requestFullscreen().catch(() => {});
  }, []);

  // Keyboard: Space/K play-pause, M mute, F fullscreen, ←/→ skip on recordings. Not while typing or in a dialog.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null;
      if (target?.closest("input:not([type=range]), textarea, select, [aria-modal='true']")) return;
      if (document.querySelector("[aria-modal='true']")) return;
      if (e.ctrlKey || e.metaKey || e.altKey) return;
      poke();
      if (!video) return;
      const onControl = target?.closest("button, input");
      if ((e.key === " " && !onControl) || e.key === "k") {
        e.preventDefault();
        togglePlay();
      } else if (e.key === "m") {
        playback.toggleMute();
      } else if (e.key === "f" && document.fullscreenEnabled) {
        toggleFullscreen();
      } else if (seekable && !onControl && (e.key === "ArrowLeft" || e.key === "ArrowRight")) {
        e.preventDefault();
        playback.skip(e.key === "ArrowLeft" ? -SKIP_SECONDS : SKIP_SECONDS);
      }
    };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, [video, seekable, playback, togglePlay, poke, toggleFullscreen]);

  const shown = visible || !canHide;
  const duration = Number.isFinite(playback.duration) ? playback.duration : 0;
  const progress = duration > 0 ? (playback.currentTime / duration) * 100 : 0;
  const barProps = {
    onPointerEnter: () => (hovering.current = true),
    onPointerLeave: () => (hovering.current = false),
  };

  return (
    <section className="player-shell">
      <div className="detail-head">
        <BackLink to={backTo} label={backLabel} />
        {logo !== undefined && <ChannelLogo src={logo} />}
        <h1 className="page-title truncate">{title}</h1>
      </div>
      {notice}

      <div
        ref={areaRef}
        className={`player-area${shown ? "" : " controls-hidden"}`}
        onPointerMove={(e) => {
          if (e.pointerType === "mouse") poke();
        }}
        onPointerDown={(e) => {
          lastPointer.current = e.pointerType;
        }}
        onClick={(e) => {
          if ((e.target as HTMLElement).tagName !== "VIDEO") return;
          // Touch: a tap shows or hides the controls. Mouse: a click plays or pauses.
          if (lastPointer.current === "touch") {
            if (shown && canHide) setVisible(false);
            else poke();
          } else {
            togglePlay();
            poke();
          }
        }}
        onDoubleClick={(e) => {
          if ((e.target as HTMLElement).tagName === "VIDEO" && document.fullscreenEnabled) toggleFullscreen();
        }}
      >
        {children}

        {(subtitle || topExtra || fullscreen || liveBadge) && (
          <div className="pc-top" {...barProps}>
            {fullscreen && (
              <Link to={backTo} className="pc-btn" aria-label={`Back to ${backLabel}`} title={`Back to ${backLabel}`}>
                <Icon d={ICONS.back} />
              </Link>
            )}
            <div className="pc-titles">
              {fullscreen && <strong className="truncate">{title}</strong>}
              {(liveBadge || subtitle) && (
                <span className="pc-subtitle">
                  {liveBadge && <span className="live-badge">Live</span>}
                  {subtitle && <span className="truncate">{subtitle}</span>}
                </span>
              )}
            </div>
            {topExtra}
          </div>
        )}

        <div className="pc-bottom" {...barProps}>
          {video && seekable && (
            <input
              type="range"
              className="pc-seek"
              min={0}
              max={duration || 1}
              step={1}
              value={Math.min(playback.currentTime, duration || 1)}
              style={{ "--p": `${progress}%` } as CSSProperties}
              onChange={(e) => playback.seek(Number(e.target.value))}
              onPointerDown={() => (dragging.current = true)}
              onPointerUp={() => (dragging.current = false)}
              aria-label="Position"
              aria-valuetext={`${formatClock(playback.currentTime)} of ${formatClock(duration)}`}
            />
          )}
          <div className="pc-row">
            {video && (
              <>
                <button
                  type="button"
                  className="pc-btn"
                  onClick={togglePlay}
                  aria-label={playback.paused ? "Play" : "Pause"}
                  title={playback.paused ? "Play (k)" : "Pause (k)"}
                >
                  <Icon d={playback.paused ? ICONS.play : ICONS.pause} filled />
                </button>
                {seekable && (
                  <>
                    <button
                      type="button"
                      className="pc-btn pc-skip"
                      onClick={() => playback.skip(-SKIP_SECONDS)}
                      aria-label="Back 10 seconds"
                      title="Back 10 seconds (←)"
                    >
                      <Icon d={ICONS.rewind} />
                      <span>10</span>
                    </button>
                    <button
                      type="button"
                      className="pc-btn pc-skip"
                      onClick={() => playback.skip(SKIP_SECONDS)}
                      aria-label="Forward 10 seconds"
                      title="Forward 10 seconds (→)"
                    >
                      <Icon d={ICONS.forward} />
                      <span>10</span>
                    </button>
                  </>
                )}
                <div className="pc-volume">
                  <button
                    type="button"
                    className="pc-btn"
                    onClick={playback.toggleMute}
                    aria-label={playback.muted ? "Unmute" : "Mute"}
                    title={playback.muted ? "Unmute (m)" : "Mute (m)"}
                  >
                    <Icon d={playback.muted || playback.volume === 0 ? ICONS.muted : ICONS.volume} />
                  </button>
                  <input
                    type="range"
                    className="pc-volume-slider"
                    min={0}
                    max={1}
                    step={0.05}
                    value={playback.muted ? 0 : playback.volume}
                    style={{ "--p": `${(playback.muted ? 0 : playback.volume) * 100}%` } as CSSProperties}
                    onChange={(e) => playback.setVolume(Number(e.target.value))}
                    aria-label="Volume"
                  />
                </div>
                {seekable && (
                  <span className="pc-time">
                    {formatClock(playback.currentTime)}
                    {duration > 0 && <> / {formatClock(duration)}</>}
                  </span>
                )}
              </>
            )}
            <span className="pc-spacer" />
            {/* Dialogs open outside the video area, so leave browser fullscreen first. */}
            <div
              className="pc-actions"
              onClickCapture={() => {
                if (document.fullscreenElement) void document.exitFullscreen().catch(() => {});
              }}
            >
              {actions}
            </div>
            {video && document.fullscreenEnabled && (
              <button
                type="button"
                className="pc-btn"
                onClick={toggleFullscreen}
                aria-label={fullscreen ? "Exit fullscreen" : "Fullscreen"}
                title={fullscreen ? "Exit fullscreen (f)" : "Fullscreen (f)"}
              >
                <Icon d={fullscreen ? ICONS.exitFs : ICONS.enterFs} />
              </button>
            )}
          </div>
        </div>
      </div>
    </section>
  );
}

/** An icon button for the control bar's actions. */
export function PlayerAction({
  label,
  title,
  onClick,
  disabled,
  children,
}: {
  label: string;
  title?: string;
  onClick: () => void;
  disabled?: boolean;
  children: ReactNode;
}) {
  return (
    <button type="button" className="pc-btn" onClick={onClick} disabled={disabled} aria-label={label} title={title ?? label}>
      {children}
    </button>
  );
}
