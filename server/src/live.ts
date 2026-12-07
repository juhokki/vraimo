import { randomUUID } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { channelAudio, channelSubtitles } from "./db.js";
import { HlsSession, playlistUrl } from "./hls.js";
import { MAIN_PLAYLIST, streamCodecs, type RenditionLayout } from "./renditions.js";
import { isRecording } from "./scheduler.js";
import { createTrackParser, resolveAudioIndex, type ParsedTracks } from "./tracks.js";
import { streamUrl } from "./xtream.js";

/**
 * Live TV carries every audio track of the channel as its own HLS audio rendition (spec CHD-15), so each player
 * picks its audio on the device and changing it never restarts the stream for others. The saved choice is the
 * default rendition. The tracks are the ones seen when the channel was last watched (just track 0 until then).
 */
function liveLayout(channelId: number): RenditionLayout {
  const tracks = channelAudio.get(channelId)?.tracks;
  return {
    audio: tracks?.length ? tracks.map((t) => ({ index: t.index, language: t.language })) : [{ index: 0, language: null }],
    defaultAudio: resolveAudioIndex(channelId),
    codecs: null,
  };
}

/** What ffmpeg's outputs depend on: the audio track numbers. Languages only label the renditions in the master. */
const layoutKey = (tracks: { index: number }[]) => tracks.map((t) => t.index).join(",");

// Players reload the live playlist every few seconds; a viewer silent for this long has left.
const VIEWER_TIMEOUT_MS = 45_000;
const SWEEP_MS = 10_000;

interface Current {
  session: HlsSession;
  channelId: number;
  channelName: string;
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
 * Starts ffmpeg for a channel and makes it the current session: the video and every subtitle stream copied, and
 * one audio rendition per audio track (liveLayout). `onCreated` runs before waiting for the first playlist (so
 * the starting viewer is counted right away).
 *
 * The renditions come from the tracks seen when the channel was last watched; the stream reports its current
 * tracks as it starts. If the track numbers differ (first watch of a channel with several tracks, or the channel
 * changed), ffmpeg is stopped right away and the session opened once more with the right ones. If only their
 * languages differ, the renditions are relabelled: the master playlist is built per request.
 */
async function openSession<T>(
  channel: { id: number; name: string },
  viewers: Current["viewers"],
  onCreated: (entry: Current) => T,
  retry = true,
  firstStartedAt = Date.now(),
): Promise<{ entry: Current; result: T }> {
  const initialViewers = new Map(viewers);
  const layout = liveLayout(channel.id);
  const parser = createTrackParser();
  const learnTracks = (tracks: ParsedTracks) => {
    channelAudio.saveTracks(channel.id, tracks.audio);
    channelSubtitles.saveTracks(channel.id, tracks.subtitles);
    // Players get the master playlist only after the first playlists exist, by when this is known.
    layout.codecs = streamCodecs(tracks.video, layout.audio.length > 0);
    if (layoutKey(tracks.audio) === layoutKey(layout.audio)) {
      layout.audio = tracks.audio.map((t) => ({ index: t.index, language: t.language }));
      // A saved choice is matched by language, which is only now known.
      layout.defaultAudio = resolveAudioIndex(channel.id);
    }
  };
  /** Why this session's renditions no longer match the stream's audio tracks, or null if they still do. */
  const tracksChanged = () => {
    const seen = channelAudio.get(channel.id)?.tracks;
    return seen?.length && layoutKey(seen) !== layoutKey(layout.audio) ? AUDIO_CHANGED : null;
  };
  const reopen = () => openSession(channel, initialViewers, onCreated, false, firstStartedAt);
  let started = false;
  let analysedAt: number | null = null;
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
    layout,
    (s, error) => {
      if (current?.session === s) current = null;
      void s.stop(`Live stream ended${error ? `: ${error}` : ""}`);
    },
    {
      // The live stream is the only connection to the provider, so learn the channel's tracks from it.
      onStderr: (chunk) => {
        const tracks = parser.push(chunk);
        if (!tracks) return;
        analysedAt = Date.now();
        learnTracks(tracks);
        if (!tracksChanged()) return;
        // Wrong renditions: don't wait for their first segments. The wait below then fails and opens it again.
        if (!started && retry) void session.stop(AUDIO_CHANGED);
        else if (started) void restartLive(channel.id).catch((err) => console.error("[live] restart failed:", err));
      },
    },
  );
  const entry: Current = { session, channelId: channel.id, channelName: channel.name, viewers };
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
  logStartup(channel.id, session.dir, firstStartedAt, analysedAt, !retry);
  return { entry, result };
}

/**
 * Logs how long a live start took, from the viewer's request, to see where the time goes: ffmpeg connecting to the
 * provider and analysing the stream ("analysed"), then the first segment of every playlist completing ("ready").
 * The first video segment's length shows how far past the target the first keyframe came.
 */
function logStartup(channelId: number, dir: string, startedAt: number, analysedAt: number | null, restarted: boolean): void {
  const secs = (ms: number) => `${(ms / 1000).toFixed(1)} s`;
  let firstSegment = "?";
  try {
    const m = /#EXTINF:([\d.]+)/.exec(fs.readFileSync(path.join(dir, MAIN_PLAYLIST), "utf8"));
    if (m) firstSegment = `${Number(m[1]).toFixed(1)} s`;
  } catch {
    // Only informational.
  }
  const analysed = analysedAt === null ? "?" : secs(analysedAt - startedAt);
  const note = restarted ? " (opened twice: the times include the first attempt)" : "";
  console.log(`[live] channel ${channelId} started: analysed ${analysed}, ready ${secs(Date.now() - startedAt)}, first segment ${firstSegment}${note}`);
}

/**
 * Reason players see (as a 410) when the shared stream restarts because the channel's audio tracks changed while
 * it ran; clients re-join on it (spec CHD-12). Choosing audio or subtitles never restarts the stream.
 */
export const AUDIO_CHANGED = "Audio track changed";
/** Reason players see when a scheduled recording takes the provider connection (web ChannelDetail checks for it). */
export const RECORDING_STARTED = "Stopped: a recording started";

/**
 * The stream reported other audio tracks after it started: restart it with renditions for them, keeping everyone
 * as viewers. Players of the old stream get a 410 with AUDIO_CHANGED and re-join.
 */
async function restartLive(channelId: number): Promise<void> {
  const old = current;
  if (!old || old.channelId !== channelId || isRecording()) return;
  current = null;
  await old.session.stop(AUDIO_CHANGED);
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
