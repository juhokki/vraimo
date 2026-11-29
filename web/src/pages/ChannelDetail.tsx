import { useEffect, useRef, useState } from "react";
import { useLocation, useParams } from "react-router";
import { api } from "../api";
import BackLink from "../components/BackLink";
import ChannelLogo from "../components/ChannelLogo";
import EpgList, { programmeDefaults } from "../components/EpgList";
import RecordingInfo from "../components/RecordingInfo";
import ErrorDialog from "../components/ErrorDialog";
import ScheduleForm from "../components/ScheduleForm";
import VideoPlayer from "../components/VideoPlayer";
import type { ScheduleDefaults, StreamSession } from "../types";
import { useApi } from "../useApi";

export default function ChannelDetail() {
  const channelId = Number(useParams().id);
  const backSearch = (useLocation().state as { from?: string } | null)?.from ?? "";
  const channel = useApi(() => api.channel(channelId), [channelId]);
  const epg = useApi(() => api.epg(channelId), [channelId]);
  const status = useApi(() => api.liveStatus(), [], 10_000);

  const [live, setLive] = useState<StreamSession | null>(null);
  const [liveError, setLiveError] = useState<string | null>(null);
  const [startingLive, setStartingLive] = useState(false);
  const [recordDefaults, setRecordDefaults] = useState<ScheduleDefaults | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const liveRef = useRef<StreamSession | null>(null);
  liveRef.current = live;

  useEffect(
    () => () => {
      if (liveRef.current) void api.stopLive(liveRef.current.sessionId).catch(() => {});
    },
    [channelId],
  );

  async function watchLive() {
    setStartingLive(true);
    setLiveError(null);
    try {
      setLive(await api.startLive(channelId));
    } catch (err) {
      setLiveError(err instanceof Error ? err.message : String(err));
    } finally {
      setStartingLive(false);
    }
  }

  const s = status.data;
  const recordingHere = s?.recordingActive && s.recordingChannelId === channelId;
  const recordingElsewhere = s?.recordingActive && !recordingHere;
  const name = channel.data?.name ?? "Channel";
  const nowIso = new Date().toISOString();
  const onNow = epg.data?.find((p) => p.start <= nowIso && p.end > nowIso);

  return (
    <section className="player-page">
      <div className="detail-head">
        <BackLink to={`/channels${backSearch}`} label="channels" />
        {channel.data && <ChannelLogo src={channel.data.logo} />}
        <h1 className="page-title truncate">{name}</h1>
        <button
          type="button"
          className="btn head-action"
          onClick={() => setRecordDefaults({ title: name, start: new Date(), durationMinutes: 60 })}
          aria-label="Manual record"
          title="Manual record"
        >
          <span className="rec-dot static" aria-hidden="true" />
          Record now
        </button>
      </div>
      {channel.error && <p className="error">{channel.error}</p>}

      <div className="player-slot">
        {live ? (
          <>
            <VideoPlayer
              key={live.sessionId}
              src={live.playlistUrl}
              onFatal={(_status, message) => {
                setLive(null);
                setLiveError(message);
                void status.reload();
              }}
            />
          </>
        ) : recordingHere && s?.recording ? (
          <RecordingInfo recording={s.recording} onStopped={() => void status.reload()} />
        ) : (
          <div className="player player-preview">
            <ChannelLogo src={channel.data?.logo ?? null} className="preview-logo" />
            <button
              type="button"
              className="play-button"
              onClick={watchLive}
              disabled={startingLive || !!recordingElsewhere}
              aria-label={`Watch ${name} live`}
            >
              {startingLive ? (
                <span className="spinner" aria-hidden="true" />
              ) : (
                <svg viewBox="0 0 24 24" aria-hidden="true">
                  <path d="M8 5.5v13l11-6.5z" />
                </svg>
              )}
            </button>
            <div className="preview-caption">
              {recordingElsewhere ? (
                <span>Live TV is unavailable while a recording is in progress</span>
              ) : startingLive ? (
                <span>Starting live stream…</span>
              ) : (
                <>
                  <span className="live-badge">Live</span>
                  {onNow && <span className="truncate">{onNow.title}</span>}
                </>
              )}
            </div>
          </div>
        )}
      </div>

      {liveError && (
        <ErrorDialog
          title="Live TV unavailable"
          message={liveError}
          onClose={() => setLiveError(null)}
          onRetry={recordingElsewhere ? undefined : () => void watchLive()}
        />
      )}

      {notice && <p className="notice">{notice}</p>}

      <div className="section-head">
        <h2>Programme guide</h2>
      </div>
      {epg.loading && !epg.data && <p className="muted center">Loading guide…</p>}
      {epg.error && <p className="error">{epg.error}</p>}
      {epg.data?.length === 0 && <p className="muted center">No guide data for this channel.</p>}
      {epg.data && epg.data.length > 0 && (
        <EpgList programmes={epg.data} onRecord={(p) => setRecordDefaults(programmeDefaults(p))} />
      )}

      {recordDefaults && (
        <ScheduleForm
          channel={{ id: channelId, name }}
          defaults={recordDefaults}
          onClose={() => setRecordDefaults(null)}
          onSaved={(saved) => {
            setRecordDefaults(null);
            setNotice(`Scheduled "${saved.title}".`);
          }}
        />
      )}
    </section>
  );
}
