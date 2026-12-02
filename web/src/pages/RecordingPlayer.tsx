import { useCallback, useEffect, useRef, useState } from "react";
import { useParams } from "react-router";
import { api } from "../api";
import BackLink from "../components/BackLink";
import ErrorDialog from "../components/ErrorDialog";
import StatusBadge from "../components/StatusBadge";
import VideoPlayer from "../components/VideoPlayer";
import { formatBytes, formatClock, formatDateTime } from "../format";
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
    <section className="player-page">
      <div className="detail-head">
        <BackLink to="/recordings" label="recordings" />
        <h1 className="page-title truncate">{r?.title ?? "Recording"}</h1>
      </div>

      <div className="player-slot">
        {session ? (
          <VideoPlayer
            key={session.sessionId}
            src={session.playlistUrl}
            startPosition={startPosition}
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
      </div>

      {error && (
        <ErrorDialog
          title="Playback error"
          message={error}
          onClose={() => setError(null)}
          onRetry={() => void start(position.current)}
        />
      )}

      {r && (
        <div className="card recording-meta">
          <div className="card-head">
            <strong className="truncate">{r.title}</strong>
            <StatusBadge status={r.status} />
          </div>
          <p className="muted">{r.channelName}</p>
          <p>
            {formatDateTime(r.startedAt)} · {formatBytes(r.sizeBytes)}
          </p>
          {session && r.status === "recording" && (
            <p className="warn small">Still recording — playback follows the live file.</p>
          )}
          {r.retryCount > 0 && <p className="warn small">Stream reconnected {r.retryCount}×</p>}
          <p className="muted small truncate" title={r.filePath}>
            {r.fileName}
          </p>
        </div>
      )}
    </section>
  );
}
