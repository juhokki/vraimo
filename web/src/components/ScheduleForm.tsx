import { useEffect, useRef, useState, type FormEvent } from "react";
import { api } from "../api";
import { toLocalInput } from "../format";
import { useToast } from "../toast";
import type { LiveInfo, Schedule, ScheduleDefaults, ScheduleInput } from "../types";
import ConfirmDialog from "./ConfirmDialog";

// A schedule starting within this window starts right away and takes the stream from live viewers.
const STARTS_NOW_MS = 60_000;
const MINUTE = 60_000;
const MAX_MINUTES = 1440;

interface Props {
  channel: { id: number; name: string };
  schedule?: Schedule;
  defaults?: ScheduleDefaults;
  onClose: () => void;
  onSaved: (schedule: Schedule) => void;
}

export default function ScheduleForm({ channel, schedule, defaults, onClose, onSaved }: Props) {
  // Read-only: the programme title, the schedule's title, or the channel name for a manual recording.
  const title = schedule?.title ?? defaults?.title ?? channel.name;
  const [start, setStart] = useState(() =>
    toLocalInput(schedule ? new Date(schedule.startTime) : (defaults?.start ?? new Date())),
  );
  const [end, setEnd] = useState(() => {
    const from = schedule ? new Date(schedule.startTime) : (defaults?.start ?? new Date());
    const minutes = schedule?.durationMinutes ?? defaults?.durationMinutes ?? 60;
    return toLocalInput(new Date(from.getTime() + minutes * MINUTE));
  });
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [pending, setPending] = useState<{ input: ScheduleInput; live: LiveInfo } | null>(null);
  const toast = useToast();
  const confirming = useRef(false);
  confirming.current = pending !== null;

  useEffect(() => {
    // Escape while the warning is open only closes the warning.
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && !confirming.current && onClose();
    document.addEventListener("keydown", onKey);
    document.body.classList.add("no-scroll");
    return () => {
      document.removeEventListener("keydown", onKey);
      document.body.classList.remove("no-scroll");
    };
  }, [onClose]);

  // Moving the start moves the end with it, so the recording keeps its length.
  function changeStart(value: string) {
    const shift = new Date(value).getTime() - new Date(start).getTime();
    const endMs = new Date(end).getTime();
    if (!Number.isNaN(shift) && !Number.isNaN(endMs)) setEnd(toLocalInput(new Date(endMs + shift)));
    setStart(value);
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    const startDate = new Date(start);
    const endDate = new Date(end);
    if (Number.isNaN(startDate.getTime())) return setError("Enter a valid start time");
    if (Number.isNaN(endDate.getTime())) return setError("Enter a valid end time");
    const durationMinutes = Math.round((endDate.getTime() - startDate.getTime()) / MINUTE);
    if (durationMinutes < 1) return setError("End must be after start");
    if (durationMinutes > MAX_MINUTES) return setError("Recording can be at most 24 hours");
    const input = { channelId: channel.id, title: title.trim(), startTime: startDate.toISOString(), durationMinutes };
    setError(null);
    if (startDate.getTime() <= Date.now() + STARTS_NOW_MS) {
      // Starting now needs the single provider connection: warn if someone is watching live TV.
      const live = (await api.liveStatus().catch(() => null))?.live;
      if (live && live.viewers > 0) return setPending({ input, live });
    }
    await save(input);
  }

  async function save(input: ScheduleInput) {
    setSaving(true);
    setError(null);
    try {
      const saved = schedule ? await api.updateSchedule(schedule.id, input) : await api.createSchedule(input);
      toast(schedule ? "Schedule saved" : `Scheduled "${saved.title}"`);
      onSaved(saved);
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setSaving(false);
    }
  }

  return (
    <div className="sheet-backdrop" onClick={onClose}>
      <form
        className="sheet"
        role="dialog"
        aria-modal="true"
        aria-labelledby="schedule-form-title"
        onClick={(e) => e.stopPropagation()}
        onSubmit={submit}
      >
        <header className="sheet-header">
          <button type="button" className="btn btn-ghost" onClick={onClose}>
            Cancel
          </button>
          <h2 id="schedule-form-title">{schedule ? "Edit schedule" : "Record"}</h2>
          {/* Focused first, so Enter saves the suggested times at once. */}
          <button type="submit" className="btn btn-primary" disabled={saving} autoFocus>
            {saving ? "Saving…" : "Save"}
          </button>
        </header>

        <div className="sheet-body">
          <div className="dialog-summary">
            <strong>{title || channel.name}</strong>
            {title !== channel.name && <span className="muted small">{channel.name}</span>}
          </div>

          <label className="field">
            <span>Start</span>
            <div className="row">
              <input type="datetime-local" value={start} onChange={(e) => changeStart(e.target.value)} required />
              <button type="button" className="btn" onClick={() => changeStart(toLocalInput(new Date()))}>
                Now
              </button>
            </div>
          </label>

          <label className="field">
            <span>End</span>
            <input type="datetime-local" value={end} onChange={(e) => setEnd(e.target.value)} required />
          </label>

          {error && (
            <p className="error" role="alert">
              {error}
            </p>
          )}
        </div>
      </form>

      {pending && (
        <div onClick={(e) => e.stopPropagation()}>
          <ConfirmDialog
            title="Start recording?"
            confirmLabel="Record"
            tone="primary"
            onClose={() => setPending(null)}
            onConfirm={async () => {
              const { input } = pending;
              setPending(null);
              await save(input);
            }}
          >
            <div className="dialog-summary">
              <strong>{pending.live.channelName}</strong>
              <span className="muted small">
                Being watched on {pending.live.viewers} {pending.live.viewers === 1 ? "device" : "devices"}
              </span>
            </div>
            <p className="muted">
              Only one channel can be streamed at a time. Recording {channel.name} now stops live TV for{" "}
              {pending.live.viewers === 1 ? "that viewer" : "those viewers"}.
            </p>
          </ConfirmDialog>
        </div>
      )}
    </div>
  );
}
