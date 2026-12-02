import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type CSSProperties } from "react";
import { Link, useNavigate } from "react-router";
import { formatTime, progressPercent } from "../format";
import type { Channel, EpgProgramme, ScheduleDefaults } from "../types";
import { useLiveStatus } from "../liveStatus";
import { useChannelEpg } from "../useChannelEpg";
import ChannelLogo from "./ChannelLogo";
import { programmeDefaults } from "./EpgList";
import ScheduleForm from "./ScheduleForm";

const PAGE_SIZE = 100;
const PX_PER_MIN = 4;
const SLOT_MIN = 30;
const MIN_SPAN_MIN = 6 * 60;
const MAX_SPAN_MIN = 48 * 60;
const MINUTE = 60_000;

const dayLabel = new Intl.DateTimeFormat(undefined, { weekday: "short", day: "numeric", month: "short" });

const floorToSlot = (ms: number) => Math.floor(ms / (SLOT_MIN * MINUTE)) * SLOT_MIN * MINUTE;
const toPx = (ms: number) => (ms / MINUTE) * PX_PER_MIN;

interface Selected {
  channel: Channel;
  programme: EpgProgramme;
}

interface Props {
  channels: Channel[];
  /** Search string of the current page, so the channel page's back link returns here. */
  from: string;
  /** The channel list itself is being (re)loaded, e.g. after switching category. */
  loading?: boolean;
}

export default function EpgGrid({ channels, from, loading = false }: Props) {
  const [scrollEl, setScrollEl] = useState<HTMLDivElement | null>(null);
  const { epg, loading: epgLoading, observe } = useChannelEpg(scrollEl);
  const [limit, setLimit] = useState(PAGE_SIZE);
  const [now, setNow] = useState(() => Date.now());
  const [selected, setSelected] = useState<Selected | null>(null);
  const [record, setRecord] = useState<{ channel: Channel; defaults: ScheduleDefaults } | null>(null);
  const scrollRef = useRef<HTMLDivElement | null>(null);
  const wrapRef = useRef<HTMLDivElement | null>(null);
  const [trackArea, setTrackArea] = useState<CSSProperties | undefined>();
  const navigate = useNavigate();

  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), MINUTE);
    return () => clearInterval(id);
  }, []);

  // New channel list (category change): back to the top-left and first page.
  useEffect(() => {
    setLimit(PAGE_SIZE);
    scrollRef.current?.scrollTo({ top: 0, left: 0 });
  }, [channels]);

  const windowStart = floorToSlot(now);
  const windowEnd = useMemo(() => {
    let latest = now + MIN_SPAN_MIN * MINUTE;
    for (const c of channels) {
      const list = epg[c.id];
      if (list?.length) latest = Math.max(latest, new Date(list[list.length - 1].end).getTime());
    }
    return Math.min(floorToSlot(latest) + SLOT_MIN * MINUTE, windowStart + MAX_SPAN_MIN * MINUTE);
  }, [channels, epg, now, windowStart]);
  const trackWidth = toPx(windowEnd - windowStart);

  const slots = useMemo(() => {
    const out: { t: number; day: string | null }[] = [];
    let lastDay = "";
    for (let t = windowStart; t < windowEnd; t += SLOT_MIN * MINUTE) {
      const day = dayLabel.format(t);
      out.push({ t, day: day !== lastDay ? day : null });
      lastDay = day;
    }
    return out;
  }, [windowStart, windowEnd]);

  const setRefs = useCallback((el: HTMLDivElement | null) => {
    scrollRef.current = el;
    setScrollEl(el);
  }, []);

  // Recreated whenever more rows render, so a still-visible sentinel triggers the next page too.
  const loadMoreRef = useCallback(
    (el: HTMLElement | null) => {
      if (!el || !scrollEl) return;
      const io = new IntersectionObserver(
        (entries) => {
          if (entries.some((e) => e.isIntersecting)) setLimit((l) => l + PAGE_SIZE);
        },
        { root: scrollEl, rootMargin: "600px 0px" },
      );
      io.observe(el);
      return () => io.disconnect();
    },
    [limit, channels, scrollEl],
  );

  const nowIso = new Date(now).toISOString();
  const showLoading = loading || epgLoading;

  // The overlay covers exactly the visible programme area: below the time header, right of the
  // channel column and inside the scrollbars, so its content is centred on the timeline.
  useLayoutEffect(() => {
    const wrap = wrapRef.current;
    const grid = scrollRef.current;
    if (!showLoading || !wrap || !grid) return;
    const measure = () => {
      const head = grid.querySelector<HTMLElement>(".epg-head");
      const corner = grid.querySelector<HTMLElement>(".epg-corner");
      if (!head || !corner) return;
      const w = wrap.getBoundingClientRect();
      const g = grid.getBoundingClientRect();
      const viewRight = g.left + grid.clientLeft + grid.clientWidth;
      const viewBottom = g.top + grid.clientTop + grid.clientHeight;
      setTrackArea({
        top: head.getBoundingClientRect().bottom - w.top,
        left: corner.getBoundingClientRect().right - w.left,
        right: w.right - viewRight,
        bottom: w.bottom - viewBottom,
      });
    };
    measure();
    const ro = new ResizeObserver(measure);
    ro.observe(grid);
    return () => ro.disconnect();
  }, [showLoading]);

  return (
    <>
      <div className="epg-grid-wrap" ref={wrapRef} aria-busy={showLoading}>
        <div className="epg-grid" ref={setRefs}>
          <div className="epg-grid-inner" style={{ width: `calc(var(--epg-ch-w) + ${trackWidth}px)` }}>
            <div className="epg-head">
              <div className="epg-corner">
                <button
                  type="button"
                  className="btn btn-ghost epg-now-btn"
                  onClick={() => scrollRef.current?.scrollTo({ left: 0, behavior: "smooth" })}
                  title="Jump to now"
                >
                  Now
                </button>
              </div>
              <div className="epg-times" style={{ width: trackWidth }}>
                {slots.map(({ t, day }) => (
                  <span key={t} className="epg-slot" style={{ left: toPx(t - windowStart) }}>
                    {day && <span className="epg-slot-day">{day}</span>}
                    {formatTime(new Date(t).toISOString())}
                  </span>
                ))}
              </div>
            </div>
  
            {channels.slice(0, limit).map((c) => {
              const list = epg[c.id];
              return (
                <div key={c.id} className="epg-row" data-channel-id={c.id} ref={observe}>
                  <Link to={`/channels/${c.id}`} state={{ from, autoplay: true }} className="epg-cell" title={c.name}>
                    <ChannelLogo src={c.logo} />
                    <span className="epg-cell-name truncate">{c.name}</span>
                  </Link>
                  <div className="epg-track" style={{ width: trackWidth }}>
                    {!list && <span className="epg-skeleton" />}
                    {list?.length === 0 && <span className="epg-empty muted small">No guide data</span>}
                    {list?.map((p) => {
                      const start = Math.max(new Date(p.start).getTime(), windowStart);
                      const end = Math.min(new Date(p.end).getTime(), windowEnd);
                      if (end <= start) return null;
                      const isNow = p.start <= nowIso && p.end > nowIso;
                      return (
                        <button
                          key={`${p.start}-${p.title}`}
                          type="button"
                          className={`epg-prog${isNow ? " now" : ""}`}
                          style={{ left: toPx(start - windowStart), width: Math.max(toPx(end - start) - 2, 2) }}
                          onClick={() =>
                            isNow
                              ? navigate(`/channels/${c.id}`, { state: { from, autoplay: true } })
                              : setSelected({ channel: c, programme: p })
                          }
                          title={p.title}
                        >
                          <span className="epg-prog-title truncate">{p.title}</span>
                          <span className="epg-prog-time truncate">
                            {formatTime(p.start)} – {formatTime(p.end)}
                          </span>
                          {isNow && (
                            <span className="progress" aria-hidden="true">
                              <span style={{ width: `${progressPercent(p.start, p.end, now)}%` }} />
                            </span>
                          )}
                        </button>
                      );
                    })}
                  </div>
                </div>
              );
            })}
  
            <div
              className="epg-nowline"
              style={{ left: `calc(var(--epg-ch-w) + ${toPx(now - windowStart)}px)` }}
              aria-hidden="true"
            />
          </div>
  
          {channels.length > limit && (
            <div ref={loadMoreRef} className="muted center small epg-more" aria-hidden="true">
              Loading more channels…
            </div>
          )}
        </div>
        {showLoading && (
          <div className="epg-loading" role="status" style={trackArea}>
            <span className="spinner" aria-hidden="true" />
            <span>{loading ? "Loading channels…" : "Loading guide…"}</span>
          </div>
        )}
      </div>

      {selected && (
        <ProgrammeDialog
          {...selected}
          from={from}
          onClose={() => setSelected(null)}
          onRecord={() => {
            setRecord({ channel: selected.channel, defaults: programmeDefaults(selected.programme) });
            setSelected(null);
          }}
        />
      )}

      {record && (
        <ScheduleForm
          channel={record.channel}
          defaults={record.defaults}
          onClose={() => setRecord(null)}
          onSaved={() => setRecord(null)}
        />
      )}
    </>
  );
}

const longDay = new Intl.DateTimeFormat(undefined, { weekday: "long", day: "numeric", month: "short" });

function ProgrammeDialog({
  channel,
  programme: p,
  from,
  onClose,
  onRecord,
}: Selected & { from: string; onClose: () => void; onRecord: () => void }) {
  const { status } = useLiveStatus();
  const nowIso = new Date().toISOString();
  const recordBlocked = !!status?.recordingActive && p.start <= nowIso && p.end > nowIso;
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
          <span className="muted small">
            {longDay.format(new Date(p.start))} · {formatTime(p.start)} – {formatTime(p.end)}
          </span>
          {p.description && <p className="programme-desc">{p.description}</p>}
        </div>
        <div className="dialog-actions">
          <Link to={`/channels/${channel.id}`} state={{ from, autoplay: true }} className="btn">
            Open channel
          </Link>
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
