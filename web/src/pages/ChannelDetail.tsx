import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { useLocation, useNavigate, useParams } from "react-router";
import { api, ApiError } from "../api";
import ConfirmDialog from "../components/ConfirmDialog";
import ChannelLogo from "../components/ChannelLogo";
import PlayerShell, { PlayerAction } from "../components/PlayerShell";
import RecordingInfo from "../components/RecordingInfo";
import ErrorDialog from "../components/ErrorDialog";
import ScheduleForm from "../components/ScheduleForm";
import TrackPrefsDialog, { type TrackChoice } from "../components/TrackPrefsDialog";
import VideoPlayer, { canShowSubtitles, VideoLoading } from "../components/VideoPlayer";
import { formatTime } from "../format";
import { claimHandoff, claimParked, getMyLive, handBackToPreview, parkViewer, peekHandoff, setLeaveOnPageHide, setMyLive } from "../liveSession";
import { useLiveStatus, useOtherViewers } from "../liveStatus";
import { programmeDefaults } from "../programme";
import { useToast } from "../toast";
import type { LiveInfo, ScheduleDefaults, StreamSession } from "../types";
import { useApi } from "../useApi";
import { trackPick } from "../trackPick";

// Reason the server gives when the shared live stream restarts with another audio track (see server live.ts).
const AUDIO_CHANGED = "Audio track changed";
// Reason when a scheduled recording takes the provider connection (server RECORDING_STARTED).
const RECORDING_STARTED = "Stopped: a recording started";

const plural = (n: number, word: string) => `${n} ${word}${n === 1 ? "" : "s"}`;

export default function ChannelDetail() {
  const channelId = Number(useParams().id);
  const location = useLocation();
  const navigate = useNavigate();
  const navState = location.state as { from?: string; autoplay?: boolean } | null;
  // Page the channel was opened from ("/channels?category=…", "/search?q=…"); the back link returns there.
  const backTo = navState?.from ?? "/channels";
  const channel = useApi(() => api.channel(channelId), [channelId]);
  const epg = useApi(() => api.epg(channelId), [channelId]);
  const status = useLiveStatus();
  const otherViewers = useOtherViewers();

  const [live, setLive] = useState<StreamSession | null>(null);
  const [liveError, setLiveError] = useState<string | null>(null);
  // Live playback ended for good (server reason, or reconnecting gave up): the last frame stays on screen
  // behind a notice with "Try again" (spec CHD-13).
  const [failed, setFailed] = useState<{ session: StreamSession; message: string } | null>(null);
  // Paused live TV (spec CHD-19): this viewer has left the server; the session's last frame stays on screen.
  const [paused, setPaused] = useState<StreamSession | null>(null);
  const [startingLive, setStartingLive] = useState(false);
  const [recordDefaults, setRecordDefaults] = useState<ScheduleDefaults | null>(null);
  // The playing <video>, for the custom controls.
  const [video, setVideo] = useState<HTMLVideoElement | null>(null);
  const [busy, setBusy] = useState<LiveInfo | null>(null);
  // This page's live TV was stopped by a recording on another channel: explain instead of showing an error.
  const [stoppedByRecording, setStoppedByRecording] = useState(false);
  const toast = useToast();
  const liveRef = useRef<StreamSession | null>(null);
  liveRef.current = live;
  // Viewer id this page just left (channel switch); the server drops it so we never block ourselves.
  const previousViewer = useRef<string | null>(null);
  const autoplayHandled = useRef<string | null>(null);
  const audio = useApi(() => api.channelAudio(channelId), [channelId]);
  const subtitles = useApi(() => api.channelSubtitles(channelId), [channelId]);
  // The settings dialog: opened with the controls' button, or by itself the first time (spec CHD-15/17).
  const [trackDialog, setTrackDialog] = useState<"settings" | "first-time" | null>(null);
  // Channel the first-time track prompt was already shown for during this visit (never nag twice).
  const promptedFor = useRef<number | null>(null);

  function endLive() {
    if (liveRef.current) setLeaveOnPageHide(liveRef.current.sessionId, false);
    setLive(null);
    setMyLive(null);
  }

  // Opened from the guide's preview of this channel: its viewer and player play on here (CH-21, CHD-03). Taken in
  // an effect (not while rendering, which React may repeat); until then the player area stays black.
  const [handoffPending, setHandoffPending] = useState(() => peekHandoff(channelId) !== null);
  useEffect(() => {
    const session = claimHandoff(channelId);
    setHandoffPending(false);
    if (!session) return;
    setLive(session);
    setMyLive({ viewerId: session.sessionId, channelId });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- once, when the page opens
  }, []);

  // Leaving the page or switching channel: only this viewer leaves; others keep watching. Going back to the guide
  // whose preview opened this channel hands it the viewer and the playing player (CH-21). Otherwise the viewer is
  // parked, so the preview (or this page's next channel) takes the stream over instead of restarting it (CHD-07).
  // A layout effect: its cleanup runs before the player's, which keeps a handed-over player playing.
  useLayoutEffect(
    () => () => {
      const session = liveRef.current;
      if (!session) return;
      if (handBackToPreview(channelId, session)) {
        setMyLive(null);
        return;
      }
      previousViewer.current = session.sessionId;
      endLive();
      parkViewer(session.sessionId);
    },
    [channelId],
  );

  async function watchLive(takeover = false) {
    setStartingLive(true);
    setLiveError(null);
    try {
      // Replace this page's own viewer (re-start, channel switch) instead of adding a second one.
      // A parked viewer (the guide's preview, or this page before a channel switch) is taken over too.
      const parked = claimParked();
      const replaces = liveRef.current?.sessionId ?? previousViewer.current ?? parked;
      if (parked && parked !== replaces) parkViewer(parked);
      const session = await api.startLive(channelId, { takeover, replaces });
      previousViewer.current = null;
      setStoppedByRecording(false);
      setFailed(null);
      setPaused(null);
      setLive(session);
      // Closing or reloading the page removes this viewer too (no cleanup runs then).
      setLeaveOnPageHide(session.sessionId, true);
      setMyLive({ viewerId: session.sessionId, channelId });
      // The server learns the channel's audio and subtitle tracks when the stream starts.
      void audio.reload();
      void subtitles.reload();
    } catch (err) {
      const details = err instanceof ApiError ? (err.body as { details?: { code?: string } } | null)?.details : null;
      if (err instanceof ApiError && err.status === 409 && details?.code === "live_busy") {
        setBusy(details as unknown as LiveInfo);
      } else {
        setLiveError(err instanceof Error ? err.message : String(err));
      }
    } finally {
      setStartingLive(false);
      void status.reload();
    }
  }

  // CHD-19: pausing releases the stream. Only this viewer leaves; the server stops it if nobody else watches.
  function pauseLive() {
    const session = liveRef.current;
    if (!session) return;
    previousViewer.current = session.sessionId;
    setPaused(session);
    endLive();
    void api.stopLive(session.sessionId).catch(() => {});
    void status.reload();
  }

  // Play after a pause: the same checks as the play button. A recording that started meanwhile blocks live
  // TV (the page then shows why); otherwise start normally, which asks before taking over another channel.
  async function resumeLive() {
    if (startingLive) return;
    setStartingLive(true);
    const current = await api.liveStatus().catch(() => null);
    void status.reload();
    if (current?.recordingActive) {
      setStartingLive(false);
      setPaused(null);
      return;
    }
    await watchLive();
  }

  // A recording took the connection while watching. Same channel: keep watching it as the recording;
  // another channel: say what happened, with a way to watch the recording.
  async function followRecording() {
    endLive();
    const current = await api.liveStatus().catch(() => null);
    void status.reload();
    const rec = current?.recording;
    if (rec && rec.channelId === channelId) {
      toast(`Recording "${rec.title}" started — switched to the recording`);
      void navigate(`/recordings/${rec.recordingId}`);
      return;
    }
    setStoppedByRecording(true);
  }

  useEffect(() => {
    setStoppedByRecording(false);
    setFailed(null);
    setPaused(null);
    setTrackDialog(null);
  }, [channelId]);
  // The notice is about that recording only: once it ends, a later recording mustn't bring it back.
  // Keyed on the status alone, so a status that hasn't caught up yet can't clear a fresh notice.
  const recordingActive = !!status.status?.recordingActive;
  useEffect(() => {
    if (!recordingActive) setStoppedByRecording(false);
  }, [recordingActive]);

  // Opened from the EPG with autoplay: start live once we know no recording blocks it, then
  // drop the flag from history so a reload or back/forward doesn't start it again.
  useEffect(() => {
    if (!navState?.autoplay || !status.status || autoplayHandled.current === location.key) return;
    // StrictMode (dev) runs effects twice; without this guard one click would start two viewers.
    autoplayHandled.current = location.key;
    void navigate(location.pathname + location.search, { replace: true, state: { from: backTo } });
    // Already playing this channel (e.g. picked it again in search): keep the stream running.
    if (getMyLive()?.channelId === channelId) return;
    if (!status.status.recordingActive) void watchLive();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- runs when the autoplay flag or the live status arrives
  }, [navState?.autoplay, status.status]);

  const s = status.status;
  const recordingHere = s?.recordingActive && s.recordingChannelId === channelId;
  const recordingElsewhere = s?.recordingActive && !recordingHere;
  const name = channel.data?.name ?? "Channel";
  const nowIso = new Date().toISOString();
  const onNow = epg.data?.find((p) => p.start <= nowIso && p.end > nowIso);
  const showViewers = !!live && otherViewers > 0 && s?.live?.channelId === channelId;
  // The playing session, or the paused or failed one (its last frame stays on screen).
  const playerSession = live ?? paused ?? failed?.session ?? null;
  // Tracks are per-channel server settings shared by everyone; they are known once the channel has been played.
  const tracks = audio.data?.tracks ?? [];
  // DVB subtitles are drawn by our player (not by the browser's native HLS fallback).
  const subtitlesShown = canShowSubtitles();
  const subTracks = subtitlesShown ? (subtitles.data?.tracks ?? []) : [];
  const hasTrackChoice = tracks.length > 1 || subTracks.length > 0;

  // First time a channel with a real choice is opened (or its tracks are discovered by playing it) and no
  // preference is saved yet: ask once. Tracks are only known after the channel has been played at least once.
  const needAudio = tracks.length > 1 && audio.data?.chosen === false;
  const needSubtitles = subTracks.length > 0 && subtitles.data?.chosen === false;
  useEffect(() => {
    if (promptedFor.current === channelId || !(needAudio || needSubtitles)) return;
    promptedFor.current = channelId;
    // Never replace the settings dialog the user opened themselves.
    setTrackDialog((open) => open ?? "first-time");
  }, [channelId, needAudio, needSubtitles]);

  // Saved per channel (every device starts with it); the player switches as soon as it's reloaded, nothing restarts.
  async function saveTrackPrefs(choice: TrackChoice) {
    await api.setChannelTracks(channelId, choice);
    await Promise.all([audio.reload(), subtitles.reload()]);
    setTrackDialog(null);
    toast(subtitlesShown ? "Audio and subtitle preferences saved" : "Audio preference saved");
  }

  return (
    <>
    <PlayerShell
      title={name}
      logo={channel.data?.logo ?? null}
      backTo={backTo}
      backLabel={backTo.startsWith("/search") ? "search results" : "channels"}
      notice={channel.error ? <p className="error">{channel.error}</p> : undefined}
      video={live || paused ? video : null}
      live
      onTogglePlay={() => (live ? pauseLive() : void resumeLive())}
      subtitle={onNow ? `${formatTime(onNow.start)} – ${formatTime(onNow.end)} · ${onNow.title}` : undefined}
      topExtra={
        showViewers ? (
          <p className="viewers-pill" role="status">
            <svg viewBox="0 0 24 24" aria-hidden="true">
              <path d="M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM2 21v-1a6 6 0 0 1 6-6h2a6 6 0 0 1 6 6v1M16 3.5a4 4 0 0 1 0 7M18 14a6 6 0 0 1 4 5.6V21" />
            </svg>
            Also watched on {plural(otherViewers, "other device")}
          </p>
        ) : undefined
      }
      actions={
        <>
          {hasTrackChoice && (
            <PlayerAction label={subtitlesShown ? "Audio & subtitles" : "Audio"} onClick={() => setTrackDialog("settings")}>
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path d="M4 6h10M18 6h2M4 12h4M12 12h8M4 18h12M20 18h0" />
                <circle cx="16" cy="6" r="2" />
                <circle cx="10" cy="12" r="2" />
                <circle cx="18" cy="18" r="2" />
              </svg>
            </PlayerAction>
          )}
          <PlayerAction
            label="Record"
            title={s?.recordingActive ? "A recording is in progress" : "Record"}
            disabled={!!s?.recordingActive}
            // The programme on now, or a manual hour when there's no guide data.
            onClick={() =>
              setRecordDefaults(onNow ? programmeDefaults(onNow) : { title: name, start: new Date(), durationMinutes: 60 })
            }
          >
            <svg viewBox="0 0 24 24" aria-hidden="true">
              <circle cx="12" cy="12" r="8" />
              <circle className="pc-rec-dot" cx="12" cy="12" r="4" />
            </svg>
          </PlayerAction>
        </>
      }
    >
        {playerSession ? (
          <>
            <VideoPlayer
              key={playerSession.sessionId}
              errorMessages
              src={playerSession.playlistUrl}
              frozen={!live}
              audio={trackPick(tracks, audio.data?.selected)}
              subtitles={trackPick(subTracks, subtitles.data?.selected)}
              onVideo={setVideo}
              overlay={
                !live && failed ? (
                  <div className="card player-notice" role="alert">
                    <strong>Live TV stopped</strong>
                    <p>{failed.message}</p>
                    {!s?.recordingActive && (
                      <div className="actions">
                        <button
                          type="button"
                          className="btn btn-primary"
                          onClick={() => void watchLive()}
                          disabled={startingLive}
                          autoFocus
                        >
                          {startingLive ? "Starting…" : "Try again"}
                        </button>
                      </div>
                    )}
                  </div>
                ) : undefined
              }
              // Restarting after a pause (CHD-19): the loading indicator over the paused picture (PC-08).
              loading={!live && !!paused && startingLive}
              onFatal={(_status, message) => {
                // Someone (maybe another device) picked other audio: the server restarted
                // the shared stream, so just re-join it instead of showing an error.
                if (message === AUDIO_CHANGED) {
                  void audio.reload();
                  void subtitles.reload();
                  void watchLive();
                  return;
                }
                if (message === RECORDING_STARTED) {
                  void followRecording();
                  return;
                }
                // Keep the last frame with a notice instead of a dialog. This viewer leaves the server
                // (it may still be counted after a lost connection); "Try again" starts a new one.
                if (live) {
                  setFailed({ session: live, message });
                  void api.stopLive(live.sessionId).catch(() => {});
                }
                endLive();
                void status.reload();
              }}
            />
          </>
        ) : handoffPending ? (
          // The preview's player arrives with the next render (CH-21).
          <div className="player" />
        ) : stoppedByRecording && recordingElsewhere && s?.recording ? (
          <div className="card player-notice" role="status">
            <span className="rec-label">
              <span className="rec-dot" aria-hidden="true" />
              Recording started
            </span>
            <p>
              Live TV stopped so <strong>{s.recording.title}</strong>
              {s.recording.channelName !== s.recording.title && <> on {s.recording.channelName}</>} can be recorded.
            </p>
            <p className="muted small">
              Only one channel can be streamed at a time. Live TV is available again when the recording ends.
            </p>
            <div className="actions">
              <button
                type="button"
                className="btn btn-primary"
                onClick={() => navigate(`/recordings/${s.recording!.recordingId}`)}
              >
                Watch recording
              </button>
            </div>
          </div>
        ) : recordingHere && s?.recording ? (
          <RecordingInfo recording={s.recording} onStopped={() => void status.reload()} />
        ) : (startingLive || (navState?.autoplay && !status.status)) && !recordingElsewhere ? (
          // Starting: the same loading indicator as the video loading after it (PC-08).
          <div className="player">
            <VideoLoading />
          </div>
        ) : (
          <div className="player player-preview">
            <ChannelLogo src={channel.data?.logo ?? null} className="preview-logo" />
            <button
              type="button"
              className="play-button"
              onClick={() => void watchLive()}
              disabled={startingLive || !!recordingElsewhere}
              aria-label={`Watch ${name} live`}
            >
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path d="M8 5.5v13l11-6.5z" />
              </svg>
            </button>
            <div className="preview-caption">
              {recordingElsewhere ? (
                <span>Live TV is unavailable while a recording is in progress</span>
              ) : (
                <>
                  <span className="live-badge">Live</span>
                  {onNow && <span className="truncate">{onNow.title}</span>}
                </>
              )}
            </div>
          </div>
        )}
    </PlayerShell>

      {liveError && (
        <ErrorDialog
          title="Live TV unavailable"
          message={liveError}
          onClose={() => setLiveError(null)}
          onRetry={s?.recordingActive ? undefined : () => void watchLive()}
        />
      )}

      {trackDialog === "first-time" && (needAudio || needSubtitles) && (
        <TrackPrefsDialog
          mode="first-time"
          channelName={name}
          audio={needAudio ? { tracks, selected: audio.data?.selected ?? 0 } : undefined}
          subtitles={needSubtitles ? { tracks: subTracks, selected: subtitles.data?.selected ?? null } : undefined}
          onSave={saveTrackPrefs}
          onClose={() => setTrackDialog(null)}
        />
      )}
      {trackDialog === "settings" && hasTrackChoice && (
        <TrackPrefsDialog
          mode="settings"
          channelName={name}
          audio={tracks.length > 1 ? { tracks, selected: audio.data?.selected ?? 0 } : undefined}
          subtitles={subTracks.length > 0 ? { tracks: subTracks, selected: subtitles.data?.selected ?? null } : undefined}
          onSave={saveTrackPrefs}
          onClose={() => setTrackDialog(null)}
        />
      )}

      {busy && (
        <ConfirmDialog
          title="Take over live TV?"
          confirmLabel="Take over"
          tone="primary"
          onClose={() => setBusy(null)}
          onConfirm={async () => {
            setBusy(null);
            await watchLive(true);
          }}
        >
          <div className="dialog-summary">
            <strong>{busy.channelName}</strong>
            <span className="muted small">Being watched on {plural(busy.viewers, "other device")}</span>
          </div>
          <p className="muted">
            Only one channel can be streamed at a time. Watching {name} stops {busy.channelName} for{" "}
            {busy.viewers === 1 ? "the other viewer" : "the other viewers"}.
          </p>
        </ConfirmDialog>
      )}


      {recordDefaults && (
        <ScheduleForm
          channel={{ id: channelId, name }}
          defaults={recordDefaults}
          onClose={() => setRecordDefaults(null)}
          onSaved={() => setRecordDefaults(null)}
        />
      )}
    </>
  );
}
