import { useEffect, useState, type FormEvent } from "react";
import { api } from "../api";
import { toLocalInput } from "../format";
import type { Schedule, ScheduleDefaults } from "../types";

const DURATION_PRESETS = [30, 60, 90, 120];

interface Props {
  channel: { id: number; name: string };
  schedule?: Schedule;
  defaults?: ScheduleDefaults;
  onClose: () => void;
  onSaved: (schedule: Schedule) => void;
}

export default function ScheduleForm({ channel, schedule, defaults, onClose, onSaved }: Props) {
  const [title, setTitle] = useState(schedule?.title ?? defaults?.title ?? channel.name);
  const [start, setStart] = useState(
    toLocalInput(schedule ? new Date(schedule.startTime) : (defaults?.start ?? new Date())),
  );
  const [duration, setDuration] = useState(String(schedule?.durationMinutes ?? defaults?.durationMinutes ?? 60));
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && onClose();
    document.addEventListener("keydown", onKey);
    document.body.classList.add("no-scroll");
    return () => {
      document.removeEventListener("keydown", onKey);
      document.body.classList.remove("no-scroll");
    };
  }, [onClose]);

  async function submit(e: FormEvent) {
    e.preventDefault();
    const durationMinutes = Number(duration);
    const startDate = new Date(start);
    if (Number.isNaN(startDate.getTime())) return setError("Enter a valid start time");
    if (!Number.isInteger(durationMinutes) || durationMinutes < 1 || durationMinutes > 1440) {
      return setError("Duration must be 1–1440 minutes");
    }
    setSaving(true);
    setError(null);
    try {
      const input = { channelId: channel.id, title: title.trim(), startTime: startDate.toISOString(), durationMinutes };
      onSaved(schedule ? await api.updateSchedule(schedule.id, input) : await api.createSchedule(input));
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
          <button type="submit" className="btn btn-primary" disabled={saving}>
            {saving ? "Saving…" : "Save"}
          </button>
        </header>

        <div className="sheet-body">
          <p className="muted truncate">{channel.name}</p>

          <label className="field">
            <span>Title</span>
            <input value={title} onChange={(e) => setTitle(e.target.value)} maxLength={200} placeholder={channel.name} />
          </label>

          <label className="field">
            <span>Start</span>
            <div className="row">
              <input type="datetime-local" value={start} onChange={(e) => setStart(e.target.value)} required />
              <button type="button" className="btn" onClick={() => setStart(toLocalInput(new Date()))}>
                Now
              </button>
            </div>
          </label>

          <label className="field">
            <span>Duration (minutes)</span>
            <input
              type="number"
              inputMode="numeric"
              min={1}
              max={1440}
              value={duration}
              onChange={(e) => setDuration(e.target.value)}
              required
            />
          </label>
          <div className="chips" role="group" aria-label="Duration presets">
            {DURATION_PRESETS.map((m) => (
              <button
                key={m}
                type="button"
                className={`chip ${Number(duration) === m ? "chip-active" : ""}`}
                onClick={() => setDuration(String(m))}
              >
                {m} min
              </button>
            ))}
          </div>

          {error && (
            <p className="error" role="alert">
              {error}
            </p>
          )}
        </div>
      </form>
    </div>
  );
}
