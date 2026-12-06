import { useEffect } from "react";
import { formatBytes, formatDateTime } from "../format";
import type { Recording } from "../types";
import StatusBadge from "./StatusBadge";

interface Props {
  recording: Recording;
  /** Playing a recording that is still being written: playback follows the growing file (spec PLY-05). */
  following: boolean;
  onClose: () => void;
}

// The recording's details, opened from the player's Info button (spec PLY-08).
export default function RecordingDetailsDialog({ recording: r, following, onClose }: Props) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && onClose();
    document.addEventListener("keydown", onKey);
    document.body.classList.add("no-scroll");
    return () => {
      document.removeEventListener("keydown", onKey);
      document.body.classList.remove("no-scroll");
    };
  }, [onClose]);

  return (
    <div className="dialog-backdrop" onClick={onClose}>
      <div
        className="dialog recording-details"
        role="dialog"
        aria-modal="true"
        aria-labelledby="recording-details-title"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="card-head">
          <h2 id="recording-details-title" className="truncate">
            {r.title}
          </h2>
          <StatusBadge status={r.status} />
        </div>
        <p className="muted">{r.channelName}</p>
        <p>
          {formatDateTime(r.startedAt)} · {formatBytes(r.sizeBytes)}
        </p>
        {following && <p className="warn small">Still recording — playback follows the live file.</p>}
        {r.retryCount > 0 && <p className="warn small">Stream reconnected {r.retryCount}×</p>}
        {r.error && <p className="error small">{r.error}</p>}
        <p className="muted small truncate" title={r.filePath}>
          {r.fileName}
        </p>
        <div className="dialog-actions">
          <button type="button" className="btn" onClick={onClose} autoFocus>
            Close
          </button>
        </div>
      </div>
    </div>
  );
}
