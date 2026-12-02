import { useState } from "react";
import { Link } from "react-router";
import { api } from "../api";
import { formatBytes, formatTime, progressPercent } from "../format";
import { useToast } from "../toast";
import type { LiveStatus } from "../types";
import { useApi } from "../useApi";
import ConfirmDialog from "./ConfirmDialog";

interface Props {
  recording: NonNullable<LiveStatus["recording"]>;
  onStopped: () => void;
}

export default function RecordingInfo({ recording: rec, onStopped }: Props) {
  const details = useApi(() => api.recording(rec.recordingId), [rec.recordingId], 10_000);
  const [confirmStop, setConfirmStop] = useState(false);
  const toast = useToast();
  const r = details.data;

  return (
    <div className="card recording-info">
      <div className="card-head">
        <span className="rec-label">
          <span className="rec-dot" aria-hidden="true" />
          Recording now
        </span>
        <span className="muted small">
          {formatTime(rec.startTime)} – {formatTime(rec.endTime)}
        </span>
      </div>
      <strong className="truncate">{rec.title}</strong>
      <div className="progress" aria-hidden="true">
        <div style={{ width: `${progressPercent(rec.startTime, rec.endTime)}%` }} />
      </div>
      {r && (
        <p className="muted small">
          {formatBytes(r.sizeBytes)} recorded
          {r.retryCount > 0 && <span className="warn"> · stream reconnected {r.retryCount}×</span>}
        </p>
      )}
      <div className="actions">
        <Link to={`/recordings/${rec.recordingId}`} className="btn btn-primary">
          Watch
        </Link>
        <button type="button" className="btn btn-danger" onClick={() => setConfirmStop(true)}>
          Stop
        </button>
      </div>

      {confirmStop && (
        <ConfirmDialog
          title="Stop recording?"
          confirmLabel="Stop recording"
          onClose={() => setConfirmStop(false)}
          onConfirm={async () => {
            await api.deleteSchedule(rec.scheduleId);
            toast("Recording stopped");
            setConfirmStop(false);
            onStopped();
          }}
        >
          <div className="dialog-summary">
            <strong>{rec.title}</strong>
            <span className="muted small">
              {formatTime(rec.startTime)} – {formatTime(rec.endTime)}
            </span>
          </div>
          <p className="muted">The recording stops now. The part recorded so far is kept in Recordings.</p>
        </ConfirmDialog>
      )}
    </div>
  );
}
