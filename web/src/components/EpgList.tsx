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
  /** A programme was chosen: the page shows its details (and the way to record it). */
  onSelect: (p: EpgProgramme) => void;
}

export default function EpgList({ programmes, onSelect }: Props) {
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
            <button type="button" className={`epg-item card ${isNow ? "epg-now" : ""}`} onClick={() => onSelect(p)}>
              <span className="epg-main">
                <span className="epg-time">
                  {formatTime(p.start)} – {formatTime(p.end)}
                  {isNow && <span className="badge badge-recording">Now</span>}
                </span>
                <strong className="epg-title">{p.title}</strong>
                {p.description && <span className="epg-desc muted small">{p.description}</span>}
                {isNow && (
                  <span className="progress" aria-hidden="true">
                    <span style={{ width: `${progressPercent(p.start, p.end)}%` }} />
                  </span>
                )}
              </span>
              <svg className="epg-item-chevron" viewBox="0 0 24 24" aria-hidden="true">
                <path d="M9 6l6 6-6 6" />
              </svg>
            </button>
          </li>
        );
      })}
    </ul>
  );
}
