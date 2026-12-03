import { randomUUID } from "node:crypto";
import { channelAudio, channelSubtitles } from "./db.js";
import { burnInVideoArgs, videoEncoder } from "./encoder.js";
import { HlsSession, playlistUrl } from "./hls.js";
import { isRecording } from "./scheduler.js";
import { createTrackParser, resolveAudioIndex, resolveSubtitleIndex, type ParsedTracks } from "./tracks.js";
import { streamUrl } from "./xtream.js";

// Players reload the live playlist every few seconds; a viewer silent for this long has left.
const VIEWER_TIMEOUT_MS = 45_000;
const SWEEP_MS = 10_000;

interface Current {
  session: HlsSession;
  channelId: number;
  channelName: string;
  /** Input audio stream being played (-map 0:a:N). */
  audioIndex: number;
  /** Subtitle stream burned into the picture (0:s:N), or null when the video is copied as-is. */
  subtitleIndex: number | null;
  /** One entry per player. clientId identifies the browser/device, so a reload or a second tab isn't "someone else". */
  viewers: Map<string, { clientId: string; lastSeen: number }>;
}

/**
 * The provider allows one connection, so there is at most one live session.
 * Any number of viewers share it; each gets its own viewer id, returned to clients as `sessionId`.
 */
let current: Current | null = null;

export class LiveConflictError extends Error {}

export class LiveBusyError extends Error {
  constructor(readonly info: LiveInfo) {
    super(`${info.channelName} is being watched on another device`);
  }
}

export interface LiveInfo {
  channelId: number;
  channelName: string;
  /** Distinct clients (devices) watching. */
  viewers: number;
  /** Distinct clients other than the one asking. */
  others: number;
  /** Whether the asking client has a player on this stream. */
  watching: boolean;
  /** Audio track being streamed (index among the channel's audio tracks). */
  audioIndex: number;
  /** Subtitle track burned into the stream, or null. */
  subtitleIndex: number | null;
}

export interface StartOptions {
  /** Stop the current stream even if other viewers are watching another channel. */
  takeover?: boolean;
  /** This client's previous viewer id; it is dropped first so a client never blocks itself. */
  replaces?: string;
  /** Stable id of the browser/device; players without one each count as their own client. */
  clientId?: string;
}

function addViewer(c: Current, clientId: string): { sessionId: string; playlistUrl: string } {
  const viewerId = randomUUID();
  c.viewers.set(viewerId, { clientId, lastSeen: Date.now() });
  return { sessionId: viewerId, playlistUrl: `${playlistUrl(c.session)}?viewer=${viewerId}` };
}

export async function startLive(
  channel: { id: number; name: string },
  { takeover = false, replaces, clientId = randomUUID() }: StartOptions = {},
): Promise<{ sessionId: string; playlistUrl: string }> {
  if (isRecording()) throw new LiveConflictError("A recording is in progress; live TV is unavailable");
  if (current && replaces) current.viewers.delete(replaces);

  if (current?.channelId === channel.id && current.session.running) return addViewer(current, clientId);

  // Only other devices need asking; this client's own leftover players (reload, other tab) are just replaced.
  const others = current ? countClients(current, clientId) : 0;
  if (others > 0 && !takeover) throw new LiveBusyError({ ...liveInfo(clientId)!, viewers: others });
  await stopLiveSession(others > 0 ? "Taken over by another device" : "Switched to another channel");

  const entry = await openSession(channel, new Map(), (e) => addViewer(e, clientId));
  return entry.result;
}

/**
 * Starts ffmpeg for a channel with its selected audio and subtitle tracks and makes it the current session.
 * With subtitles on, the video is re-encoded with them drawn in (GPU when available); otherwise it is copied.
 * `onCreated` runs before waiting for the first playlist (so the starting viewer is counted right away).
 *
 * Tracks are chosen from the list seen when the channel was last watched; the stream reports its current
 * list as it starts. If that list resolves the saved choice to other tracks (a track went away or the
 * order changed), the session is opened once more with the right tracks, also when ffmpeg failed because
 * a chosen subtitle stream no longer exists.
 */
async function openSession<T>(
  channel: { id: number; name: string },
  viewers: Current["viewers"],
  onCreated: (entry: Current) => T,
  retry = true,
): Promise<{ entry: Current; result: T }> {
  const initialViewers = new Map(viewers);
  const audioIndex = resolveAudioIndex(channel.id);
  const subtitleIndex = resolveSubtitleIndex(channel.id);
  const videoArgs = subtitleIndex === null ? undefined : burnInVideoArgs(subtitleIndex, await videoEncoder());
  const parser = createTrackParser();
  const learnTracks = (tracks: ParsedTracks) => {
    channelAudio.saveTracks(channel.id, tracks.audio);
    channelSubtitles.saveTracks(channel.id, tracks.subtitles);
  };
  /** Why this session's tracks no longer match the saved choice, or null if they still do. */
  const tracksChanged = () =>
    resolveSubtitleIndex(channel.id) !== subtitleIndex ? SUBTITLES_CHANGED : resolveAudioIndex(channel.id) !== audioIndex ? AUDIO_CHANGED : null;
  const reopen = () => openSession(channel, initialViewers, onCreated, false);
  let started = false;
  const session = new HlsSession(
    "live",
    [
      "-rw_timeout", "15000000",
      "-reconnect", "1",
      "-reconnect_streamed", "1",
      "-reconnect_on_network_error", "1",
      "-reconnect_delay_max", "10",
      "-i", streamUrl(channel.id),
    ],
    (s, error) => {
      if (current?.session === s) current = null;
      void s.stop(`Live stream ended${error ? `: ${error}` : ""}`);
    },
    {
      audioIndex,
      videoArgs,
      // The live stream is the only connection to the provider, so learn the channel's tracks from it.
      onStderr: (chunk) => {
        const tracks = parser.push(chunk);
        if (!tracks) return;
        learnTracks(tracks);
        // Normally known before the first playlist (handled below); this covers a slower report.
        const reason = tracksChanged();
        if (started && reason) void restartLiveMedia(channel.id, reason).catch((err) => console.error("[live] restart failed:", err));
      },
    },
  );
  const entry: Current = { session, channelId: channel.id, channelName: channel.name, audioIndex, subtitleIndex, viewers };
  current = entry;
  const result = onCreated(entry);
  session.start();
  try {
    await session.waitForPlaylist();
  } catch (err) {
    // ffmpeg has exited, so all of its output has been read.
    const tracks = parser.finish();
    if (tracks) learnTracks(tracks);
    if (current === entry) current = null;
    await session.stop("Failed to start live stream");
    if (retry && tracksChanged()) {
      console.log(`[live] channel ${channel.id}: tracks changed since last watched; starting again`);
      return reopen();
    }
    throw err;
  }
  const reason = tracksChanged();
  if (retry && reason && current === entry) {
    console.log(`[live] channel ${channel.id}: tracks changed since last watched; restarting`);
    current = null;
    await session.stop(reason);
    return reopen();
  }
  started = true;
  return { entry, result };
}

/** Reasons players see (as a 410) when the shared stream restarts with other tracks; clients re-join on these. */
export const AUDIO_CHANGED = "Audio track changed";
export const SUBTITLES_CHANGED = "Subtitles changed";
/** Reason players see when a scheduled recording takes the provider connection (web ChannelDetail checks for it). */
export const RECORDING_STARTED = "Stopped: a recording started";

/**
 * The channel's audio or subtitle choice changed: restart its live stream with the new tracks, keeping
 * everyone as viewers. Players of the old stream get a 410 with `reason` and re-join.
 */
export async function restartLiveMedia(channelId: number, reason: string): Promise<void> {
  const old = current;
  if (!old || old.channelId !== channelId || isRecording()) return;
  if (old.audioIndex === resolveAudioIndex(channelId) && old.subtitleIndex === resolveSubtitleIndex(channelId)) return;
  current = null;
  await old.session.stop(reason);
  await openSession({ id: old.channelId, name: old.channelName }, old.viewers, () => undefined);
}

/** A viewer leaves; the stream stops when nobody is left. Ids of the HLS session itself stop it outright. */
export async function leaveLive(id: string): Promise<void> {
  if (!current) return;
  if (current.session.id === id) return stopLiveSession("Stopped by viewer");
  if (!current.viewers.delete(id)) return;
  if (current.viewers.size === 0) await stopLiveSession("Stopped by viewer");
}

/** Stops the live stream for every viewer (e.g. a recording needs the connection). */
export async function stopLiveSession(reason: string): Promise<void> {
  if (!current) return;
  const { session } = current;
  current = null;
  await session.stop(reason);
}

/** Called for every HLS request; playlist reloads carry `?viewer=` and keep that viewer alive. */
export function touchLiveViewer(hlsSessionId: string, viewerId: unknown): void {
  if (typeof viewerId !== "string" || current?.session.id !== hlsSessionId) return;
  const viewer = current.viewers.get(viewerId);
  if (viewer) viewer.lastSeen = Date.now();
}

/** Distinct clients on the stream, optionally excluding one. */
function countClients(c: Current, excludeClientId?: string): number {
  const ids = new Set([...c.viewers.values()].map((v) => v.clientId));
  if (excludeClientId) ids.delete(excludeClientId);
  return ids.size;
}

export function liveInfo(clientId?: string): LiveInfo | null {
  if (!current) return null;
  const viewers = countClients(current);
  const others = countClients(current, clientId);
  return {
    channelId: current.channelId,
    channelName: current.channelName,
    viewers,
    others,
    watching: viewers > others,
    audioIndex: current.audioIndex,
    subtitleIndex: current.subtitleIndex,
  };
}

export function liveChannelId(): number | null {
  return current?.channelId ?? null;
}

setInterval(() => {
  if (!current) return;
  const cutoff = Date.now() - VIEWER_TIMEOUT_MS;
  for (const [id, v] of current.viewers) if (v.lastSeen < cutoff) current.viewers.delete(id);
  if (current.viewers.size === 0) {
    console.log(`[live] stopping session for channel ${current.channelId}: no viewers`);
    void stopLiveSession("Stopped: no viewers");
  }
}, SWEEP_MS).unref();
