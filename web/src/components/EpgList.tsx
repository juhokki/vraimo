import { formatTime, progressPercent } from "../format";
import type { EpgProgramme, ScheduleDefaults } from "../types";

export function programmeDefaults(p: EpgProgramme): ScheduleDefaults {
  const start = new Date(Math.max(Date.now(), new Date(p.start).getTime()));
  const durationMinutes = Math.max(1, Math.ceil((new Date(p.end).getTime() - start.getTime()) / 60_000));
  return { title: p.title, start, durationMinutes };
}

const dayLabel = new Intl.DateTimeFormat(undefined, { weekday: "long", day: "numeric", month: "short" });

interface Props {
  programmes: EpgProgramme[];
  onRecord: (p: EpgProgramme) => void;
}

export default function EpgList({ programmes, onRecord }: Props) {
  const nowIso = new Date().toISOString();
  let lastDay = "";
  return (
    <ul className="epg-list">
      {programmes.map((p) => {
        const isNow = p.start <= nowIso && p.end > nowIso;
        const day = dayLabel.format(new Date(p.start));
        const showDay = day !== lastDay;
        lastDay = day;
        return (
          <li key={`${p.start}-${p.title}`}>
            {showDay && <h3 className="epg-day">{day}</h3>}
            <div className={`epg-item card ${isNow ? "epg-now" : ""}`}>
              <div className="epg-main">
                <div className="epg-time">
                  {formatTime(p.start)} – {formatTime(p.end)}
                  {isNow && <span className="badge badge-recording">Now</span>}
                </div>
                <strong className="epg-title">{p.title}</strong>
                {p.description && <p className="epg-desc muted small">{p.description}</p>}
                {isNow && (
                  <div className="progress" aria-hidden="true">
                    <div style={{ width: `${progressPercent(p.start, p.end)}%` }} />
                  </div>
                )}
              </div>
              <button
                type="button"
                className="btn btn-icon-text"
                onClick={() => onRecord(p)}
                aria-label={`Record ${p.title}`}
              >
                <span className="rec-dot static" aria-hidden="true" />
                Record
              </button>
            </div>
          </li>
        );
      })}
    </ul>
  );
}
