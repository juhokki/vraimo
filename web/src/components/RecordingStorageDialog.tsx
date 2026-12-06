import { useEffect, type ReactNode } from "react";
import { api } from "../api";
import { formatBytes, formatDuration } from "../format";
import { useApi } from "../useApi";

interface Props {
  onClose: () => void;
}

const hours = (h: number) => (h >= 1 ? formatDuration(Math.floor(h) * 60) : formatDuration(Math.round(h * 60)));

function Row({ label, children }: { label: string; children: ReactNode }) {
  return (
    <>
      <dt className="muted">{label}</dt>
      <dd>{children}</dd>
    </>
  );
}

// Disk space and recording totals, opened from the info button next to the Recordings title (spec REC-06).
export default function RecordingStorageDialog({ onClose }: Props) {
  const { data: s, error, loading } = useApi(() => api.recordingStorage(), [], 10_000);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && onClose();
    document.addEventListener("keydown", onKey);
    document.body.classList.add("no-scroll");
    return () => {
      document.removeEventListener("keydown", onKey);
      document.body.classList.remove("no-scroll");
    };
  }, [onClose]);

  const disk = s?.disk;
  const used = disk ? disk.totalBytes - disk.freeBytes : 0;
  const pct = (n: number) => (disk && disk.totalBytes > 0 ? `${Math.min(100, (n / disk.totalBytes) * 100)}%` : "0%");
  const recPart = s ? Math.min(s.recordings.totalBytes, used) : 0;
  const upcomingTooBig = !!(disk && s?.upcoming.estimatedBytes && s.upcoming.estimatedBytes > disk.freeBytes);

  return (
    <div className="dialog-backdrop" onClick={onClose}>
      <div
        className="dialog storage-dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="storage-title"
        onClick={(e) => e.stopPropagation()}
      >
        <h2 id="storage-title">Storage</h2>
        {error && <p className="error">{error}</p>}
        {loading && !s && (
          <div className="loading-state" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>Loading…</span>
          </div>
        )}
        {s && (
          <div className="dialog-body">
            {disk ? (
              <div className="storage-disk">
                <div className="storage-bar" aria-hidden="true">
                  <span className="storage-bar-rec" style={{ width: pct(recPart) }} />
                  <span className="storage-bar-other" style={{ width: pct(used - recPart) }} />
                </div>
                <div className="storage-legend small">
                  <span>
                    <i className="dot dot-rec" /> Recordings {formatBytes(s.recordings.totalBytes)}
                  </span>
                  <span>
                    <i className="dot dot-other" /> Other {formatBytes(used - recPart)}
                  </span>
                  <span>
                    <i className="dot dot-free" /> Free {formatBytes(disk.freeBytes)}
                  </span>
                </div>
                <p className="muted small">
                  {formatBytes(disk.freeBytes)} free of {formatBytes(disk.totalBytes)}
                </p>
              </div>
            ) : (
              <p className="muted small">Disk space is not available.</p>
            )}

            <dl className="storage-list">
              <Row label="Recordings">
                {s.recordings.count}
                {s.recordings.count > 0 && (
                  <span className="muted">
                    {" "}
                    ({[
                      `${s.recordings.completed} completed`,
                      s.recordings.failed && `${s.recordings.failed} failed`,
                      s.recordings.inProgress && `${s.recordings.inProgress} in progress`,
                    ]
                      .filter(Boolean)
                      .join(" · ")}
                    )
                  </span>
                )}
              </Row>
              <Row label="Total size">{formatBytes(s.recordings.totalBytes)}</Row>
              <Row label="Total length">{formatDuration(Math.round(s.recordings.totalSeconds / 60))}</Row>
              {s.bytesPerHour !== null && <Row label="Average size">{formatBytes(s.bytesPerHour)} per hour</Row>}
              {s.bytesPerHour !== null && disk && (
                <Row label="Space left for">about {hours(disk.freeBytes / s.bytesPerHour)} of recording</Row>
              )}
              <Row label="Upcoming">
                {s.upcoming.count === 0
                  ? "No scheduled recordings"
                  : `${s.upcoming.count} scheduled · ${formatDuration(s.upcoming.minutes)}`}
                {s.upcoming.count > 0 && s.upcoming.estimatedBytes !== null && (
                  <span className={upcomingTooBig ? "warn" : "muted"}>
                    {" "}
                    · about {formatBytes(s.upcoming.estimatedBytes)}
                    {upcomingTooBig && " — more than the free space"}
                  </span>
                )}
              </Row>
              <Row label="Playback cache">{formatBytes(s.playbackCacheBytes)}</Row>
              <Row label="Save folder">
                <span className="storage-path">{s.saveFolder}</span>
              </Row>
            </dl>
          </div>
        )}
        <div className="dialog-actions">
          <button type="button" className="btn" onClick={onClose} autoFocus>
            Close
          </button>
        </div>
      </div>
    </div>
  );
}
