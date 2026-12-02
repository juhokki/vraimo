import { useEffect } from "react";
import { Link } from "react-router";
import { formatTime, progressPercent } from "../format";
import { useLiveStatus } from "../liveStatus";
import type { EpgProgramme } from "../types";
import ChannelLogo from "./ChannelLogo";

const longDay = new Intl.DateTimeFormat(undefined, { weekday: "long", day: "numeric", month: "short" });

interface Props {
  channel: { id: number; name: string; logo: string | null };
  programme: EpgProgramme;
  /** Shows "Open channel" (guide only); the value is the back-link search of the page it was opened from. */
  openChannelFrom?: string;
  onClose: () => void;
  onRecord: () => void;
}

/** Programme details with Record (spec section 6); used by the guide grid and the channel page. */
export default function ProgrammeDialog({ channel, programme: p, openChannelFrom, onClose, onRecord }: Props) {
  const { status } = useLiveStatus();
  const nowIso = new Date().toISOString();
  const isNow = p.start <= nowIso && p.end > nowIso;
  const recordBlocked = !!status?.recordingActive && isNow;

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
        className="dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="programme-title"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="programme-head">
          <ChannelLogo src={channel.logo} />
          <span className="muted small truncate">{channel.name}</span>
          <button type="button" className="btn btn-ghost dialog-close" onClick={onClose} aria-label="Close">
            ✕
          </button>
        </div>
        <h2 id="programme-title">{p.title}</h2>
        <div className="dialog-body">
          <span className="muted small programme-when">
            {longDay.format(new Date(p.start))} · {formatTime(p.start)} – {formatTime(p.end)}
            {isNow && <span className="badge badge-recording">Now</span>}
          </span>
          {isNow && (
            <div className="progress" aria-hidden="true">
              <div style={{ width: `${progressPercent(p.start, p.end)}%` }} />
            </div>
          )}
          {p.description && <p className="programme-desc">{p.description}</p>}
        </div>
        <div className="dialog-actions">
          {openChannelFrom !== undefined && (
            <Link to={`/channels/${channel.id}`} state={{ from: openChannelFrom, autoplay: true }} className="btn">
              Open channel
            </Link>
          )}
          <button
            type="button"
            className="btn btn-primary btn-icon-text"
            onClick={onRecord}
            disabled={recordBlocked}
            title={recordBlocked ? "A recording is in progress" : undefined}
            autoFocus
          >
            <span className="rec-dot static" aria-hidden="true" />
            Record
          </button>
        </div>
      </div>
    </div>
  );
}
