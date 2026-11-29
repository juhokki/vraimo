import { lazy, Suspense } from "react";
import { Navigate, NavLink, Route, Routes } from "react-router";
import Channels from "./pages/Channels";
import Recordings from "./pages/Recordings";
import Schedules from "./pages/Schedules";

const ChannelDetail = lazy(() => import("./pages/ChannelDetail"));
const RecordingPlayer = lazy(() => import("./pages/RecordingPlayer"));

const tabs = [
  { to: "/channels", label: "Channels", icon: "M4 7h16v11H4zM9 3l3 4 3-4" },
  { to: "/schedules", label: "Schedules", icon: "M12 7v5l3 2M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18z" },
  { to: "/recordings", label: "Recordings", icon: "M4 5h16v14H4zM8 5v14M16 5v14" },
];

export default function App() {
  return (
    <div className="app">
      <nav className="nav" aria-label="Main">
        <span className="nav-brand">
          <img src="/logo.svg" alt="" width={28} height={28} />
          Vraimo
        </span>
        <div className="nav-tabs">
          {tabs.map((t) => (
            <NavLink key={t.to} to={t.to} className="nav-tab">
              <svg className="nav-icon" viewBox="0 0 24 24" aria-hidden="true">
                <path d={t.icon} />
              </svg>
              <span>{t.label}</span>
            </NavLink>
          ))}
        </div>
      </nav>
      <main className="main">
        <Suspense fallback={<p className="muted center">Loading…</p>}>
          <Routes>
            <Route path="/" element={<Navigate to="/channels" replace />} />
            <Route path="/channels" element={<Channels />} />
            <Route path="/channels/:id" element={<ChannelDetail />} />
            <Route path="/schedules" element={<Schedules />} />
            <Route path="/recordings" element={<Recordings />} />
            <Route path="/recordings/:id" element={<RecordingPlayer />} />
            <Route path="*" element={<Navigate to="/channels" replace />} />
          </Routes>
        </Suspense>
      </main>
    </div>
  );
}
