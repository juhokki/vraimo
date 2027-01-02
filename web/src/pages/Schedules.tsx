import { useState } from "react";
import { api } from "../api";
import ConfirmDialog from "../components/ConfirmDialog";
import ScheduleForm from "../components/ScheduleForm";
import StatusBadge from "../components/StatusBadge";
import { formatDateTime, formatDuration, formatTime } from "../format";
import { useLiveStatus } from "../liveStatus";
import { useToast } from "../toast";
import type { Schedule } from "../types";
import { useApi } from "../useApi";

export default function Schedules() {
  const { data: loaded, error, loading, reload } = useApi(() => api.schedules(), [], 10_000);
  // Removed on the server: gone from the list at once, even if a reload that started earlier still has them.
  const [gone, setGone] = useState<ReadonlySet<number>>(new Set());
  const data = loaded && loaded.filter((item) => !gone.has(item.id));
  const [editing, setEditing] = useState<Schedule | null>(null);
  const [removing, setRemoving] = useState<Schedule | null>(null);
  const toast = useToast();
  const { reload: reloadStatus } = useLiveStatus();

  const actions = (s: Schedule) => (
    <div className="actions">
      {s.status === "scheduled" && (
        <button type="button" className="btn" onClick={() => setEditing(s)}>
          Edit
        </button>
      )}
      <button type="button" className="btn btn-danger" onClick={() => setRemoving(s)}>
        {s.status === "recording" ? "Stop" : "Delete"}
      </button>
    </div>
  );

  return (
    <section>
      <h1 className="page-title">Schedules</h1>
      {error && <p className="error">{error}</p>}
      {loading && !data && (
        <div className="loading-state" role="status">
          <span className="spinner" aria-hidden="true" />
          <span>Loading schedules…</span>
        </div>
      )}
      {data?.length === 0 && <p className="muted center">No upcoming schedules. Pick a channel to record.</p>}

      {data && data.length > 0 && (
        <>
          <ul className="card-list mobile-only">
            {data.map((s) => (
              <li key={s.id} className="card">
                <div className="card-head">
                  <strong className="truncate">{s.title}</strong>
                  <StatusBadge status={s.status} />
                </div>
                <p className="muted truncate">{s.channelName}</p>
                <p>
                  {formatDateTime(s.startTime)} – {formatTime(s.endTime)}{" "}
                  <span className="muted">({formatDuration(s.durationMinutes)})</span>
                </p>
                {s.error && <p className="error small">{s.error}</p>}
                {actions(s)}
              </li>
            ))}
          </ul>

          <table className="table desktop-only">
            <thead>
              <tr>
                <th>Title</th>
                <th>Channel</th>
                <th>Start</th>
                <th>Duration</th>
                <th>Status</th>
                <th aria-label="Actions" />
              </tr>
            </thead>
            <tbody>
              {data.map((s) => (
                <tr key={s.id}>
                  <td>
                    {s.title}
                    {s.error && <div className="error small">{s.error}</div>}
                  </td>
                  <td>{s.channelName}</td>
                  <td>{formatDateTime(s.startTime)}</td>
                  <td>{formatDuration(s.durationMinutes)}</td>
                  <td>
                    <StatusBadge status={s.status} />
                  </td>
                  <td>{actions(s)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}

      {editing && (
        <ScheduleForm
          channel={{ id: editing.channelId, name: editing.channelName }}
          schedule={editing}
          onClose={() => setEditing(null)}
          onSaved={() => {
            setEditing(null);
            void reload();
          }}
        />
      )}

      {removing && (
        <ConfirmDialog
          title={removing.status === "recording" ? "Stop recording?" : "Delete schedule?"}
          confirmLabel={removing.status === "recording" ? "Stop recording" : "Delete"}
          onClose={() => setRemoving(null)}
          onConfirm={async () => {
            await api.deleteSchedule(removing.id);
            setGone((g) => new Set(g).add(removing.id));
            toast(removing.status === "recording" ? "Recording stopped" : "Schedule deleted");
            setRemoving(null);
            void reload();
            void reloadStatus(); // The badge in the navigation (APP-11)
          }}
        >
          <div className="dialog-summary">
            <strong>{removing.title}</strong>
            <span className="muted">{removing.channelName}</span>
            <span className="muted small">
              {formatDateTime(removing.startTime)} – {formatTime(removing.endTime)}
            </span>
          </div>
          <p className="muted">
            {removing.status === "recording"
              ? "The recording stops now. The part recorded so far is kept in Recordings."
              : "The schedule is removed. Any existing recordings are kept."}
          </p>
        </ConfirmDialog>
      )}
    </section>
  );
}
