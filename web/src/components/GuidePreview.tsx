import { useEffect, useRef, useState } from "react";
import { api, ApiError } from "../api";
import { formatTime, progressPercent } from "../format";
import {
  claimHandoff,
  claimParked,
  clearPreviewReturn,
  isHandedOff,
  parkViewer,
  setLeaveOnPageHide,
  setPreviewLive,
  startHandoff,
} from "../liveSession";
import { trackPick } from "../trackPick";
import type { Channel, EpgProgramme, LiveInfo, StreamSession } from "../types";
import { useApi } from "../useApi";
import ChannelLogo from "./ChannelLogo";
import ConfirmDialog from "./ConfirmDialog";
import VideoPlayer, { canShowSubtitles, VideoLoading } from "./VideoPlayer";

// Server reason when the shared stream restarted with other audio: rejoin silently (as CHD-12).
const AUDIO_CHANGED = "Audio track changed";
const RECORDING_BLOCKS = "Live TV is unavailable while a recording is in progress";

export interface PreviewSelection {
  channel: Channel;
  /** The programme on now, or null for a "No programme" cell. */
  programme: EpgProgramme | null;
}

interface Props {
  selection: PreviewSelection | null;
  /** The cell keyboard focus is on, whose text is shown without playing it (CH-20); null = the selection's. */
  browsing?: PreviewSelection | null;
  /** Changing it starts the preview again (choosing the selected cell after a failure). */
  retryKey: number;
  /** Whether the preview has failed, so choosing the selected cell retries it instead of opening the channel. */
  onFailedChange: (failed: boolean) => void;
  /** Opens the selected channel's page (clicking the player or the title). */
  onOpen: () => void;
}

const plural = (n: number, word: string) => `${n} ${word}${n === 1 ? "" : "s"}`;

/**
 * The guide's preview (spec CH-20, CH-21): a small live player for the selected channel and the programme's
 * details. Opening the channel it plays hands its viewer and player to the channel page, which plays on, and going
 * back hands them back. Otherwise its viewer is parked when the selection changes or the guide goes, so the next start (another selection, or the
 * channel page) takes the stream over instead of restarting it.
 */
export default function GuidePreview({ selection, browsing, retryKey, onFailedChange, onOpen }: Props) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), 60_000);
    return () => clearInterval(id);
  }, []);
  const channel = selection?.channel ?? null;
  const channelId = channel?.id ?? null;
  const [session, setSession] = useState<StreamSession | null>(null);
  const [starting, setStarting] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const [busy, setBusy] = useState<LiveInfo | null>(null);
  const [restart, setRestart] = useState(0);
  const takeoverRef = useRef(false);
  const viewerRef = useRef<string | null>(null);
  const onFailedRef = useRef(onFailedChange);
  onFailedRef.current = onFailedChange;

  const audio = useApi(() => (channelId ? api.channelAudio(channelId) : Promise.resolve(null)), [channelId]);
  const subtitles = useApi(() => (channelId ? api.channelSubtitles(channelId) : Promise.resolve(null)), [channelId]);

  const fail = (text: string | null) => {
    setMessage(text);
    onFailedRef.current(text !== null);
  };

  // Shown again: the channel page hands back only to the preview that opened it.
  useEffect(clearPreviewReturn, []);

  useEffect(() => {
    if (channelId === null) return;
    let cancelled = false;
    setBusy(null);
    fail(null);
    // Back from the channel page: its viewer and playing player play on here (CH-21).
    const back = claimHandoff(channelId);
    // StrictMode (dev) runs this again at once: the next run takes the handed-back player again.
    let fresh = true;
    setTimeout(() => (fresh = false), 0);
    const cleanup = () => {
      cancelled = true;
      setPreviewLive(channelId, null);
      const viewer = viewerRef.current;
      viewerRef.current = null;
      if (back && fresh && viewer === back.sessionId) {
        startHandoff(channelId, back);
        return;
      }
      // Handed to the channel page, which plays on with it (CH-21).
      if (viewer && !isHandedOff(viewer)) {
        setLeaveOnPageHide(viewer, false);
        parkViewer(viewer);
      }
    };
    if (back) {
      viewerRef.current = back.sessionId;
      setLeaveOnPageHide(back.sessionId, true);
      setSession(back);
      setStarting(false);
      setPreviewLive(channelId, back);
      return cleanup;
    }
    setSession(null);
    setStarting(true);
    const takeover = takeoverRef.current;
    takeoverRef.current = false;
    void (async () => {
      try {
        const s = await api.startLive(channelId, { takeover, replaces: claimParked() });
        // Gone meanwhile (e.g. a double click opened the channel page): hand the viewer on.
        if (cancelled) {
          parkViewer(s.sessionId);
          return;
        }
        viewerRef.current = s.sessionId;
        setLeaveOnPageHide(s.sessionId, true);
        setSession(s);
        // Opening this channel hands the stream to the channel page (CH-21).
        setPreviewLive(channelId, s);
        // The server learns the channel's tracks from the stream.
        void audio.reload();
        void subtitles.reload();
      } catch (err) {
        if (cancelled) return;
        const details = err instanceof ApiError ? (err.body as { details?: { code?: string } } | null)?.details : null;
        if (err instanceof ApiError && err.status === 409 && details?.code === "live_busy") {
          setBusy(details as unknown as LiveInfo);
          fail("Live TV is being watched on another device");
        } else if (err instanceof ApiError && err.status === 409 && details?.code === "recording") {
          fail(RECORDING_BLOCKS);
        } else {
          fail(err instanceof Error ? err.message : String(err));
        }
      } finally {
        if (!cancelled) setStarting(false);
      }
    })();
    return cleanup;
    // eslint-disable-next-line react-hooks/exhaustive-deps -- starts again only for a new channel, retry or restart
  }, [channelId, retryKey, restart]);

  // Nothing selected: nothing is failing.
  useEffect(() => {
    if (channelId === null) fail(null);
  }, [channelId]);

  const subtitlesShown = canShowSubtitles();
  // While browsing with the keyboard the text follows the focused cell; the player stays on the selection.
  const info = browsing ?? selection;
  const programme = info?.programme ?? null;
  const nowIso = new Date(now).toISOString();
  const onAir = programme && programme.start <= nowIso && programme.end > nowIso;

  return (
    <div className="guide-preview">
      <div
        className={`guide-preview-player${channel && !message ? " clickable" : ""}`}
        // Mouse only: the title button is the keyboard way to open the channel.
        onClick={channel && !message ? onOpen : undefined}
      >
        {session && !message ? (
          <VideoPlayer
            key={session.sessionId}
            src={session.playlistUrl}
            audio={trackPick(audio.data?.tracks ?? [], audio.data?.selected)}
            subtitles={subtitlesShown ? trackPick(subtitles.data?.tracks ?? [], subtitles.data?.selected) : null}
            onFatal={(_status, reason) => {
              if (reason === AUDIO_CHANGED) {
                setRestart((r) => r + 1);
                return;
              }
              // Playback has ended: this viewer leaves now (it may still be counted after a lost connection).
              const viewer = viewerRef.current;
              viewerRef.current = null;
              if (channelId !== null) setPreviewLive(channelId, null);
              if (viewer) {
                setLeaveOnPageHide(viewer, false);
                void api.stopLive(viewer).catch(() => {});
              }
              fail(`Live TV stopped · ${reason}`);
            }}
          />
        ) : starting ? (
          // The same loading indicator as the video loading after it (PC-08).
          <div className="guide-preview-empty">
            <VideoLoading />
          </div>
        ) : (
          <div className="guide-preview-empty" role="status">
            <span>{message ?? (channel ? "" : "Select a programme to preview it")}</span>
          </div>
        )}
      </div>
      <div className="guide-preview-info">
        {info && (
          <>
            <div className="guide-preview-channel">
              <ChannelLogo src={info.channel.logo} />
              <span className="truncate">{info.channel.name}</span>
            </div>
            <div className="guide-preview-title-row">
              <button type="button" className="guide-preview-title" onClick={onOpen} title={`Watch ${channel?.name ?? info.channel.name}`}>
                {programme?.title ?? "No programme"}
              </button>
              {programme?.imdb && (
                // CH-20: the rating follows the title and always fits; the title is shortened first.
                <span className="imdb-rating" title={`IMDb ${programme.imdb.rating.toFixed(1)} (${programme.imdb.votes.toLocaleString()} votes)`}>
                  <span className="imdb-star" aria-hidden="true">
                    ★
                  </span>{" "}
                  {programme.imdb.rating.toFixed(1)} <span className="muted">IMDb</span>
                </span>
              )}
            </div>
            {programme && (
              <>
                <span className="muted small">
                  {formatTime(programme.start)} – {formatTime(programme.end)}
                </span>
                {onAir && (
                  <span className="progress" aria-hidden="true">
                    <span style={{ width: `${progressPercent(programme.start, programme.end, now)}%` }} />
                  </span>
                )}
                {programme.description && <p className="guide-preview-desc muted small">{programme.description}</p>}
              </>
            )}
          </>
        )}
      </div>

      {busy && (
        <ConfirmDialog
          title="Take over live TV?"
          confirmLabel="Take over"
          tone="primary"
          onClose={() => setBusy(null)}
          onConfirm={() => {
            setBusy(null);
            takeoverRef.current = true;
            setRestart((r) => r + 1);
          }}
        >
          <div className="dialog-summary">
            <strong>{busy.channelName}</strong>
            <span className="muted small">Being watched on {plural(busy.viewers, "other device")}</span>
          </div>
          <p className="muted">
            Only one channel can be streamed at a time. Watching {channel?.name} stops {busy.channelName} for{" "}
            {busy.viewers === 1 ? "the other viewer" : "the other viewers"}.
          </p>
        </ConfirmDialog>
      )}
    </div>
  );
}
