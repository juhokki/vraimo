import { useLayoutEffect, useRef } from "react";
import { useLocation, useNavigate } from "react-router";
import { useLiveStatus } from "../liveStatus";
import { useMyLive } from "../liveSession";

/** Shown under the top bar: someone else's live stream to join, or a recording in progress to watch. */
export default function StatusBanner() {
  const { status } = useLiveStatus();
  const mine = useMyLive();
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const ref = useRef<HTMLDivElement>(null);

  const live = status?.live;
  const rec = status?.recording;
  // Only other devices count: this browser's own leftover player (e.g. after a reload) doesn't.
  const showLive = !!live && live.others > 0 && mine?.channelId !== live.channelId;
  const showRec = !!rec && pathname !== `/recordings/${rec.recordingId}`;

  // Publish the banner height so full-height pages (the EPG) can subtract it.
  useLayoutEffect(() => {
    const root = document.documentElement;
    const el = ref.current;
    if (!el) {
      root.style.setProperty("--banner-h", "0px");
      return;
    }
    const update = () => root.style.setProperty("--banner-h", `${el.offsetHeight}px`);
    update();
    const ro = new ResizeObserver(update);
    ro.observe(el);
    return () => {
      ro.disconnect();
      root.style.setProperty("--banner-h", "0px");
    };
  }, [showLive, showRec]);

  if (!showLive && !showRec) return null;

  return (
    <div className="status-banners" ref={ref}>
      {showRec && rec && (
        <div className="status-banner warn" role="status">
          <span className="rec-dot" aria-hidden="true" />
          <span className="status-banner-text">
            Recording <strong>{rec.title}</strong>
            {rec.channelName && rec.channelName !== rec.title && <span className="muted"> · {rec.channelName}</span>}
          </span>
          <button type="button" className="btn status-banner-btn" onClick={() => navigate(`/recordings/${rec.recordingId}`)}>
            Watch recording
          </button>
        </div>
      )}
      {showLive && live && (
        <div className="status-banner ok" role="status">
          <svg className="status-banner-icon" viewBox="0 0 24 24" aria-hidden="true">
            <path d="M4 7h16v11H4zM9 3l3 4 3-4" />
          </svg>
          <span className="status-banner-text">
            <strong>{live.channelName}</strong> is being watched on another device
          </span>
          <button
            type="button"
            className="btn status-banner-btn"
            onClick={() => navigate(`/channels/${live.channelId}`, { state: { autoplay: true } })}
          >
            Join
          </button>
        </div>
      )}
    </div>
  );
}
