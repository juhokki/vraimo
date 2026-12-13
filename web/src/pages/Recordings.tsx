import { useState } from "react";
import { Link } from "react-router";
import { api } from "../api";
import ConfirmDialog from "../components/ConfirmDialog";
import RecordingStorageDialog from "../components/RecordingStorageDialog";
import StatusBadge from "../components/StatusBadge";
import { formatBytes, formatDateTime, formatDuration } from "../format";
import { useToast } from "../toast";
import type { Recording } from "../types";
import { useApi } from "../useApi";

function duration(r: Recording): string {
  if (!r.endedAt) return "in progress";
  const minutes = Math.round((new Date(r.endedAt).getTime() - new Date(r.startedAt).getTime()) / 60_000);
  return formatDuration(Math.max(minutes, 0));
}

const playable = (r: Recording) => r.status !== "failed" && r.sizeBytes > 0;

export default function Recordings() {
  const { data: loaded, error, loading, reload } = useApi(() => api.recordings(), [], 10_000);
  // Removed on the server: gone from the list at once, even if a reload that started earlier still has them.
  const [gone, setGone] = useState<ReadonlySet<number>>(new Set());
  const data = loaded && loaded.filter((item) => !gone.has(item.id));
  const [deleting, setDeleting] = useState<Recording | null>(null);
  const [showStorage, setShowStorage] = useState(false);
  const toast = useToast();

  const actions = (r: Recording) => (
    <div className="actions">
      {playable(r) && (
        <Link to={`/recordings/${r.id}`} className="btn btn-primary">
          Play
        </Link>
      )}
      {r.status !== "recording" && (
        <button type="button" className="btn btn-danger" onClick={() => setDeleting(r)}>
          Delete
        </button>
      )}
    </div>
  );

  return (
    <section>
      <div className="title-row">
        <h1 className="page-title">Recordings</h1>
        <button
          type="button"
          className="info-btn"
          onClick={() => setShowStorage(true)}
          aria-label="Storage info"
          title="Storage info"
        >
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <circle cx="12" cy="12" r="9" />
            <path d="M12 11v5M12 8h.01" />
          </svg>
        </button>
      </div>
      {error && <p className="error">{error}</p>}
      {loading && !data && (
        <div className="loading-state" role="status">
          <span className="spinner" aria-hidden="true" />
          <span>Loading recordings…</span>
        </div>
      )}
      {data?.length === 0 && <p className="muted center">No recordings yet.</p>}

      {data && data.length > 0 && (
        <>
          <ul className="card-list mobile-only">
            {data.map((r) => (
              <li key={r.id} className="card">
                <div className="card-head">
                  <strong className="truncate">{r.title}</strong>
                  <StatusBadge status={r.status} />
                </div>
                <p className="muted truncate">{r.channelName}</p>
                <p>
                  {formatDateTime(r.startedAt)} · {duration(r)} · {formatBytes(r.sizeBytes)}
                </p>
                {r.retryCount > 0 && <p className="warn small">Stream reconnected {r.retryCount}×</p>}
                {r.error && <p className="error small">{r.error}</p>}
                <p className="muted small truncate" title={r.filePath}>
                  {r.fileName}
                </p>
                {actions(r)}
              </li>
            ))}
          </ul>

          <table className="table desktop-only">
            <thead>
              <tr>
                <th>Title</th>
                <th>Channel</th>
                <th>Started</th>
                <th>Duration</th>
                <th>Size</th>
                <th>Retries</th>
                <th>Status</th>
                <th>File</th>
                <th aria-label="Actions" />
              </tr>
            </thead>
            <tbody>
              {data.map((r) => (
                <tr key={r.id}>
                  <td>
                    {r.title}
                    {r.error && <div className="error small">{r.error}</div>}
                  </td>
                  <td>{r.channelName}</td>
                  <td>{formatDateTime(r.startedAt)}</td>
                  <td>{duration(r)}</td>
                  <td>{formatBytes(r.sizeBytes)}</td>
                  <td>{r.retryCount}</td>
                  <td>
                    <StatusBadge status={r.status} />
                  </td>
                  <td className="truncate file-cell" title={r.filePath}>
                    {r.fileName}
                  </td>
                  <td>{actions(r)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}

      {showStorage && <RecordingStorageDialog onClose={() => setShowStorage(false)} />}

      {deleting && (
        <ConfirmDialog
          title="Delete recording?"
          confirmLabel="Delete"
          onClose={() => setDeleting(null)}
          onConfirm={async () => {
            await api.deleteRecording(deleting.id);
            setGone((g) => new Set(g).add(deleting.id));
            toast("Recording deleted");
            setDeleting(null);
            void reload();
          }}
        >
          <div className="dialog-summary">
            <strong>{deleting.title}</strong>
            <span className="muted">{deleting.channelName}</span>
            <span className="muted small">
              {formatDateTime(deleting.startedAt)} · {formatBytes(deleting.sizeBytes)}
            </span>
          </div>
          <p className="muted">The video file is permanently deleted from disk. This cannot be undone.</p>
        </ConfirmDialog>
      )}
    </section>
  );
}
