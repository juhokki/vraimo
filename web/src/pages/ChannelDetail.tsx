import { useEffect, useRef, useState } from "react";
import { useLocation, useNavigate, useParams } from "react-router";
import { api, ApiError } from "../api";
import BackLink from "../components/BackLink";
import ConfirmDialog from "../components/ConfirmDialog";
import ChannelLogo from "../components/ChannelLogo";
import EpgList, { programmeDefaults } from "../components/EpgList";
import ProgrammeDialog from "../components/ProgrammeDialog";
import RecordingInfo from "../components/RecordingInfo";
import ErrorDialog from "../components/ErrorDialog";
import ScheduleForm from "../components/ScheduleForm";
import TrackPrefsDialog, { type TrackChoice } from "../components/TrackPrefsDialog";
import VideoPlayer from "../components/VideoPlayer";
import { getMyLive, setMyLive } from "../liveSession";
import { useLiveStatus, useOtherViewers } from "../liveStatus";
import { useToast } from "../toast";
import type { EpgProgramme, LiveInfo, ScheduleDefaults, StreamSession } from "../types";
import { useApi } from "../useApi";

// Reasons the server gives when the shared live stream restarts with other tracks (see server live.ts).
const TRACKS_CHANGED = new Set(["Audio track changed", "Subtitles changed"]);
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
  const [startingLive, setStartingLive] = useState(false);
  const [recordDefaults, setRecordDefaults] = useState<ScheduleDefaults | null>(null);
  const [selectedProgramme, setSelectedProgramme] = useState<EpgProgramme | null>(null);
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
  // The "Audio & subtitles" dialog: opened with the header button, or by itself the first time (spec CHD-15/17).
  const [trackDialog, setTrackDialog] = useState<"settings" | "first-time" | null>(null);
  // Channel the first-time track prompt was already shown for during this visit (never nag twice).
  const promptedFor = useRef<number | null>(null);

  function endLive() {
    setLive(null);
    setMyLive(null);
  }

  // Leaving the page or switching channel: only this viewer leaves; others keep watching.
  useEffect(
    () => () => {
      const session = liveRef.current;
      if (!session) return;
      previousViewer.current = session.sessionId;
      endLive();
      void api.stopLive(session.sessionId).catch(() => {});
    },
    [channelId],
  );

  async function watchLive(takeover = false) {
    setStartingLive(true);
    setLiveError(null);
    try {
      // Replace this page's own viewer (re-start, channel switch) instead of adding a second one.
      const replaces = liveRef.current?.sessionId ?? previousViewer.current ?? undefined;
      const session = await api.startLive(channelId, { takeover, replaces });
      previousViewer.current = null;
      setStoppedByRecording(false);
      setFailed(null);
      setLive(session);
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

  // A recording took the connection while watching. Same channel: keep watching it as the recording;
  // another channel: say what happened, with a way to watch the recording.
  async function followRecording() {
    endLive();
    const current = await api.liveStatus().catch(() => null);
    void status.reload();
    const rec = current?.recording;
    if (rec && rec.channelId === channelId) {
      toast(`Recording "${rec.title}" started — switched to the recording`);
      navigate(`/recordings/${rec.recordingId}`);
      return;
    }
    setStoppedByRecording(true);
  }

  useEffect(() => {
    setStoppedByRecording(false);
    setFailed(null);
    setSelectedProgramme(null);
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
    navigate(location.pathname + location.search, { replace: true, state: { from: backTo } });
    // Already playing this channel (e.g. picked it again in search): keep the stream running.
    if (getMyLive()?.channelId === channelId) return;
    if (!status.status.recordingActive) void watchLive();
  }, [navState?.autoplay, status.status]);

  const s = status.status;
  const recordingHere = s?.recordingActive && s.recordingChannelId === channelId;
  const recordingElsewhere = s?.recordingActive && !recordingHere;
  const name = channel.data?.name ?? "Channel";
  const nowIso = new Date().toISOString();
  const onNow = epg.data?.find((p) => p.start <= nowIso && p.end > nowIso);
  const showViewers = !!live && otherViewers > 0 && s?.live?.channelId === channelId;
  // The playing session, or the one that failed (its last frame stays behind the notice).
  const playerSession = live ?? failed?.session ?? null;
  // Tracks are per-channel server settings shared by everyone; they are known once the channel has been played.
  const tracks = audio.data?.tracks ?? [];
  const subTracks = subtitles.data?.tracks ?? [];
  const hasTrackChoice = tracks.length > 1 || subTracks.length > 0;

  // First time a channel with a real choice is opened (or its tracks are discovered by playing it) and no
  // preference is saved yet: ask once. Tracks are only known after the channel has been played at least once.
  const needAudio = tracks.length > 1 && audio.data?.chosen === false;
  const needSubs = subTracks.length > 0 && subtitles.data?.chosen === false;
  useEffect(() => {
    if (promptedFor.current === channelId || !(needAudio || needSubs)) return;
    promptedFor.current = channelId;
    // Never replace the settings dialog the user opened themselves.
    setTrackDialog((open) => open ?? "first-time");
  }, [channelId, needAudio, needSubs]);

  async function saveTrackPrefs(choice: TrackChoice) {
    const audioChanged = choice.audio !== undefined && choice.audio !== audio.data?.selected;
    const subsChanged = choice.subtitles !== undefined && choice.subtitles !== subtitles.data?.selected;
    await api.setChannelTracks(channelId, choice);
    await Promise.all([audio.reload(), subtitles.reload()]);
    setTrackDialog(null);
    toast("Audio and subtitle preferences saved");
    // The server restarted the shared stream only if something differs from what is playing; follow it.
    if (liveRef.current && (audioChanged || subsChanged)) await watchLive();
  }

  return (
    <section className="player-page">
      <div className="detail-head">
        <BackLink to={backTo} label={backTo.startsWith("/search") ? "search results" : "channels"} />
        {channel.data && <ChannelLogo src={channel.data.logo} />}
        <h1 className="page-title truncate">{name}</h1>
        {hasTrackChoice && (
          <button
            type="button"
            className="btn btn-ghost head-icon-btn"
            onClick={() => setTrackDialog("settings")}
            aria-label="Audio & subtitles"
            title="Audio & subtitles"
          >
            <svg viewBox="0 0 24 24" aria-hidden="true">
              <path d="M4 6h10M18 6h2M4 12h4M12 12h8M4 18h12M20 18h0" />
              <circle cx="16" cy="6" r="2" />
              <circle cx="10" cy="12" r="2" />
              <circle cx="18" cy="18" r="2" />
            </svg>
          </button>
        )}
        <button
          type="button"
          className="btn btn-ghost head-icon-btn"
          onClick={() => setRecordDefaults({ title: name, start: new Date(), durationMinutes: 60 })}
          disabled={!!s?.recordingActive}
          aria-label="Record"
          title={s?.recordingActive ? "A recording is in progress" : "Record"}
        >
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <circle cx="12" cy="12" r="8" />
            <circle className="head-rec-dot" cx="12" cy="12" r="4" />
          </svg>
        </button>
      </div>
      {channel.error && <p className="error">{channel.error}</p>}

      <div className="player-slot">
        {playerSession ? (
          <>
            <VideoPlayer
              key={playerSession.sessionId}
              src={playerSession.playlistUrl}
              frozen={!live}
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
              onFatal={(_status, message) => {
                // Someone (maybe another device) picked other audio or subtitles: the server restarted
                // the shared stream, so just re-join it instead of showing an error.
                if (TRACKS_CHANGED.has(message)) {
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
              {startingLive ? (
                <span className="spinner" aria-hidden="true" />
              ) : (
                <svg viewBox="0 0 24 24" aria-hidden="true">
                  <path d="M8 5.5v13l11-6.5z" />
                </svg>
              )}
            </button>
            <div className="preview-caption">
              {recordingElsewhere ? (
                <span>Live TV is unavailable while a recording is in progress</span>
              ) : startingLive ? (
                <span>Starting live stream…</span>
              ) : (
                <>
                  <span className="live-badge">Live</span>
                  {onNow && <span className="truncate">{onNow.title}</span>}
                </>
              )}
            </div>
          </div>
        )}

        {showViewers && (
          <div className="player-meta">
            <p className="viewers-pill" role="status">
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path d="M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM2 21v-1a6 6 0 0 1 6-6h2a6 6 0 0 1 6 6v1M16 3.5a4 4 0 0 1 0 7M18 14a6 6 0 0 1 4 5.6V21" />
              </svg>
              Also watched on {plural(otherViewers, "other device")}
            </p>
          </div>
        )}
      </div>

      {liveError && (
        <ErrorDialog
          title="Live TV unavailable"
          message={liveError}
          onClose={() => setLiveError(null)}
          onRetry={s?.recordingActive ? undefined : () => void watchLive()}
        />
      )}

      {trackDialog === "first-time" && (needAudio || needSubs) && (
        <TrackPrefsDialog
          mode="first-time"
          channelName={name}
          audio={needAudio ? { tracks, selected: audio.data?.selected ?? 0 } : undefined}
          subtitles={needSubs ? { tracks: subTracks, selected: subtitles.data?.selected ?? null } : undefined}
          recordingHere={!!recordingHere}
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
          recordingHere={!!recordingHere}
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


      <div className="section-head">
        <h2>Programme guide</h2>
      </div>
      {epg.loading && !epg.data && (
        <div className="loading-state" role="status">
          <span className="spinner" aria-hidden="true" />
          <span>Loading guide…</span>
        </div>
      )}
      {epg.error && <p className="error">{epg.error}</p>}
      {epg.data?.length === 0 && <p className="muted center">No guide data for this channel.</p>}
      {epg.data && epg.data.length > 0 && (
        <EpgList programmes={epg.data} onSelect={setSelectedProgramme} />
      )}

      {selectedProgramme && (
        <ProgrammeDialog
          channel={{ id: channelId, name, logo: channel.data?.logo ?? null }}
          programme={selectedProgramme}
          onClose={() => setSelectedProgramme(null)}
          onRecord={() => {
            setRecordDefaults(programmeDefaults(selectedProgramme));
            setSelectedProgramme(null);
          }}
        />
      )}

      {recordDefaults && (
        <ScheduleForm
          channel={{ id: channelId, name }}
          defaults={recordDefaults}
          onClose={() => setRecordDefaults(null)}
          onSaved={() => setRecordDefaults(null)}
        />
      )}
    </section>
  );
}
