import { lazy, Suspense } from "react";
import { Navigate, NavLink, Route, Routes } from "react-router";
import ChannelSearch from "./components/ChannelSearch";
import StatusBanner from "./components/StatusBanner";
import { LiveStatusProvider, useLiveStatus } from "./liveStatus";
import Channels from "./pages/Channels";
import Recordings from "./pages/Recordings";
import Schedules from "./pages/Schedules";
import SearchResults from "./pages/SearchResults";
import { ToastProvider } from "./toast";

const ChannelDetail = lazy(() => import("./pages/ChannelDetail"));
const RecordingPlayer = lazy(() => import("./pages/RecordingPlayer"));

const tabs = [
  { to: "/channels", label: "Channels", icon: "M4 7h16v11H4zM9 3l3 4 3-4" },
  { to: "/schedules", label: "Schedules", icon: "M12 7v5l3 2M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18z" },
  { to: "/recordings", label: "Recordings", icon: "M4 5h16v14H4zM8 5v14M16 5v14" },
];

const SEARCH_ICON = "M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM20 20l-4-4";

/** How many schedules are upcoming or being recorded, next to "Schedules" (spec APP-11). */
function SchedulesBadge() {
  const count = useLiveStatus().status?.activeSchedules ?? 0;
  if (count === 0) return null;
  return (
    <span className="nav-badge" role="img" aria-label={`${count} upcoming or recording`}>
      {count > 99 ? "99+" : count}
    </span>
  );
}

export default function App() {
  return (
    <LiveStatusProvider>
      <ToastProvider>
        <div className="app">
          <nav className="nav" aria-label="Main">
            <span className="nav-brand">
              <img src="/logo.svg" alt="Vraimo" width={28} height={28} />
            </span>
            <div className="nav-tabs">
              {tabs.map((t) => (
                <NavLink key={t.to} to={t.to} className="nav-tab">
                  <svg className="nav-icon" viewBox="0 0 24 24" aria-hidden="true">
                    <path d={t.icon} />
                  </svg>
                  <span>{t.label}</span>
                  {t.to === "/schedules" && <SchedulesBadge />}
                </NavLink>
              ))}
              {/* Small screens: Search is a page of its own (large screens use the field in the top bar). */}
              <NavLink to="/search" className="nav-tab mobile-search-tab">
                <svg className="nav-icon" viewBox="0 0 24 24" aria-hidden="true">
                  <path d={SEARCH_ICON} />
                </svg>
                <span>Search</span>
              </NavLink>
            </div>
            <ChannelSearch variant="dropdown" />
          </nav>
          <StatusBanner />
          <main className="main">
            <Suspense
              fallback={
                <div className="loading-state" role="status">
                  <span className="spinner" aria-hidden="true" />
                  <span>Loading…</span>
                </div>
              }
            >
              <Routes>
                <Route path="/" element={<Navigate to="/channels" replace />} />
                <Route path="/channels" element={<Channels />} />
                <Route path="/channels/:id" element={<ChannelDetail />} />
                <Route path="/search" element={<ChannelSearch variant="page" />} />
                <Route path="/search/results" element={<SearchResults />} />
                <Route path="/schedules" element={<Schedules />} />
                <Route path="/recordings" element={<Recordings />} />
                <Route path="/recordings/:id" element={<RecordingPlayer />} />
                <Route path="*" element={<Navigate to="/channels" replace />} />
              </Routes>
            </Suspense>
          </main>
        </div>
      </ToastProvider>
    </LiveStatusProvider>
  );
}
