import { useCallback, useEffect, useRef, useState } from "react";
import { useParams } from "react-router";
import { api } from "../api";
import ErrorDialog from "../components/ErrorDialog";
import PlayerShell, { PlayerAction } from "../components/PlayerShell";
import RecordingDetailsDialog from "../components/RecordingDetailsDialog";
import TrackPrefsDialog from "../components/TrackPrefsDialog";
import { trackPick } from "../trackPick";
import VideoPlayer, { canShowSubtitles } from "../components/VideoPlayer";
import { formatClock, formatDateTime } from "../format";
import type { PlaybackSession } from "../types";
import { useApi } from "../useApi";

// Automatic restarts in a row; the count resets once a session has played this far past its start.
const MAX_AUTO_RESTARTS = 3;
const RESTART_RESET_SECONDS = 10;
const SAVE_INTERVAL_MS = 3000;
const MIN_RESUME_SECONDS = 5;

const storageKey = (id: number) => `recording-position:${id}`;

function loadPosition(id: number): number {
  const t = Number(localStorage.getItem(storageKey(id)));
  return Number.isFinite(t) && t >= MIN_RESUME_SECONDS ? t : 0;
}

function savePosition(id: number, seconds: number): void {
  try {
    localStorage.setItem(storageKey(id), String(Math.floor(seconds)));
  } catch {
    // Storage full or disabled; resuming is best-effort.
  }
}

export default function RecordingPlayer() {
  const recordingId = Number(useParams().id);
  const recording = useApi(() => api.recording(recordingId), [recordingId], 15_000);
  const [session, setSession] = useState<PlaybackSession | null>(null);
  const [startPosition, setStartPosition] = useState(0);
  const [resumeAt, setResumeAt] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [stopped, setStopped] = useState(false);
  const [video, setVideo] = useState<HTMLVideoElement | null>(null);
  const [showDetails, setShowDetails] = useState(false);
  // PLY-09: the recording's audio and subtitle tracks, chosen for this playback only (subtitles off at first).
  const tracks = useApi(() => api.recordingTracks(recordingId), [recordingId]);
  const audioTracks = tracks.data?.audio ?? [];
  const subtitlesShown = canShowSubtitles();
  const subTracks = subtitlesShown ? (tracks.data?.subtitles ?? []) : [];
  const hasTrackChoice = audioTracks.length > 1 || subTracks.length > 0;
  const [audioChoice, setAudioChoice] = useState<number | null>(null);
  const [subChoice, setSubChoice] = useState<number | null>(null);
  const [showAudio, setShowAudio] = useState(false);
  const position = useRef(0);
  const lastSaved = useRef(0);
  const restarts = useRef(0);

  const start = useCallback(
    async (from: number) => {
      setError(null);
      setStopped(false);
      setResumeAt(null);
      position.current = from;
      try {
        const s = await api.playRecording(recordingId);
        setStartPosition(from);
        setSession(s);
      } catch (err) {
        setError(err instanceof Error ? err.message : String(err));
        setStopped(true);
      }
    },
    [recordingId],
  );

  useEffect(() => {
    restarts.current = 0;
    const saved = loadPosition(recordingId);
    if (saved > 0) setResumeAt(saved);
    else void start(0);
  }, [recordingId, start]);

  const r = recording.data;

  return (
    <>
    <PlayerShell
      title={r?.title ?? "Recording"}
      backTo="/recordings"
      backLabel="recordings"
      subtitle={
        r ? (
          <>
            {r.channelName} · {formatDateTime(r.startedAt)}
            {session && r.status === "recording" && <> · Still recording</>}
          </>
        ) : undefined
      }
      video={session ? video : null}
      seekable
      actions={
        <>
          {hasTrackChoice && (
            <PlayerAction label={subtitlesShown ? "Audio & subtitles" : "Audio"} onClick={() => setShowAudio(true)}>
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path d="M4 6h10M18 6h2M4 12h4M12 12h8M4 18h12M20 18h0" />
                <circle cx="16" cy="6" r="2" />
                <circle cx="10" cy="12" r="2" />
                <circle cx="18" cy="18" r="2" />
              </svg>
            </PlayerAction>
          )}
          {r && (
            <PlayerAction label="Details" onClick={() => setShowDetails(true)}>
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <circle cx="12" cy="12" r="9" />
                <path d="M12 11v6M12 7.5v.5" />
              </svg>
            </PlayerAction>
          )}
        </>
      }
    >
        {session ? (
          <VideoPlayer
            key={session.sessionId}
            onVideo={setVideo}
            src={session.playlistUrl}
            startPosition={startPosition}
            audio={trackPick(audioTracks, audioChoice)}
            subtitles={trackPick(subTracks, subChoice)}
            onTimeUpdate={(t) => {
              position.current = t;
              // This session is really playing: later interruptions get their own automatic restarts.
              if (t - startPosition >= RESTART_RESET_SECONDS) restarts.current = 0;
              if (Date.now() - lastSaved.current > SAVE_INTERVAL_MS) {
                lastSaved.current = Date.now();
                savePosition(recordingId, t);
              }
            }}
            onEnded={() => localStorage.removeItem(storageKey(recordingId))}
            onFatal={(status, message) => {
              setSession(null);
              // 410 = server replaced the session (e.g. recording finished); resume from the same spot.
              if (status === 410 && restarts.current < MAX_AUTO_RESTARTS) {
                restarts.current++;
                void recording.reload();
                void start(position.current);
              } else {
                setError(message);
                setStopped(true);
              }
            }}
          />
        ) : resumeAt !== null ? (
          <div className="card resume-prompt">
            <p>You were watching this recording.</p>
            <div className="actions">
              <button type="button" className="btn" onClick={() => void start(0)}>
                Play from the beginning
              </button>
              <button type="button" className="btn btn-primary" onClick={() => void start(resumeAt)} autoFocus>
                Resume from {formatClock(resumeAt)}
              </button>
            </div>
          </div>
        ) : stopped || error ? (
          <div className="player player-preview">
            <button
              type="button"
              className="play-button"
              onClick={() => void start(position.current)}
              aria-label="Play"
            >
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path d="M8 5.5v13l11-6.5z" />
              </svg>
            </button>
          </div>
        ) : (
          <div className="player player-preview">
            <div className="loading-state" role="status">
              <span className="spinner" aria-hidden="true" />
              <span>Preparing playback…</span>
            </div>
          </div>
        )}
    </PlayerShell>

      {error && (
        <ErrorDialog
          title="Playback error"
          message={error}
          onClose={() => setError(null)}
          onRetry={() => void start(position.current)}
        />
      )}

      {showAudio && hasTrackChoice && (
        <TrackPrefsDialog
          mode="settings"
          channelName={r?.title ?? "Recording"}
          audio={audioTracks.length > 1 ? { tracks: audioTracks, selected: audioChoice ?? audioTracks[0].index } : undefined}
          subtitles={subTracks.length > 0 ? { tracks: subTracks, selected: subChoice } : undefined}
          onSave={async (choice) => {
            if (choice.audio !== undefined) setAudioChoice(choice.audio);
            if (choice.subtitles !== undefined) setSubChoice(choice.subtitles);
            setShowAudio(false);
          }}
          onClose={() => setShowAudio(false)}
        />
      )}

      {showDetails && r && (
        <RecordingDetailsDialog
          recording={r}
          following={!!session && r.status === "recording"}
          onClose={() => setShowDetails(false)}
        />
      )}
    </>
  );
}
