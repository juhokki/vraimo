import { randomUUID } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { channelAudio, channelSubtitles } from "./db.js";
import { HlsSession, playlistUrl, tsStreamUrl } from "./hls.js";
import { ProviderInput } from "./providerInput.js";
import { liveTsOutputArgs, MAIN_PLAYLIST, streamCodecs, type RenditionLayout } from "./renditions.js";
import { isRecording } from "./scheduler.js";
import { createTrackParser, resolveAudioIndex, type ParsedTracks } from "./tracks.js";
import { TsFanout } from "./tsFanout.js";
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

/**
 * Stream analysis for channels watched before: ffmpeg reads up to this much of the stream (µs) to learn its
 * streams' details before it starts. Its default (5 s) is mostly spent waiting for subtitle packets, which the
 * outputs don't need, while the tracks are already known. Too short for a channel whose keyframes are further
 * apart: ffmpeg then can't tell the video's size and fails to start, and the channel falls back to full analysis.
 */
const SHORT_ANALYSIS_US = "1000000";
/** Channels whose start failed with short analysis (until the server restarts): they always get full analysis. */
const needsFullAnalysis = new Set<number>();
/** ffmpeg could not start its outputs because analysis ended before it knew a stream's details. */
const MISSING_PARAMETERS = /incorrect codec parameters/i;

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
  /**
   * What the client plays, so the answer comes once that can start: "hls" (playlistUrl) once every playlist
   * exists, "ts" (streamUrl) once the MPEG-TS stream has its first keyframe.
   */
  format?: LiveFormat;
}

export type LiveFormat = "hls" | "ts";

export interface LiveStart {
  sessionId: string;
  playlistUrl: string;
  streamUrl: string;
}

function addViewer(c: Current, clientId: string): LiveStart {
  const viewerId = randomUUID();
  c.viewers.set(viewerId, { clientId, lastSeen: Date.now() });
  return {
    sessionId: viewerId,
    playlistUrl: `${playlistUrl(c.session)}?viewer=${viewerId}`,
    streamUrl: `${tsStreamUrl(c.session)}?viewer=${viewerId}`,
  };
}

/** Waits until a session can be played in `format`. */
const waitForFormat = (session: HlsSession, format: LiveFormat) =>
  format === "ts" ? session.waitForTsStream() : session.waitForPlaylist();

export async function startLive(
  channel: { id: number; name: string },
  { takeover = false, replaces, clientId = randomUUID(), format = "hls" }: StartOptions = {},
): Promise<LiveStart> {
  if (isRecording()) throw new LiveConflictError("A recording is in progress; live TV is unavailable");
  if (current && replaces) current.viewers.delete(replaces);

  if (current?.channelId === channel.id && current.session.running) {
    // The stream may still be starting for a client of the other format.
    const result = addViewer(current, clientId);
    await waitForFormat(current.session, format);
    return result;
  }

  // Only other devices need asking; this client's own leftover players (reload, other tab) are just replaced.
  const others = current ? countClients(current, clientId) : 0;
  if (others > 0 && !takeover) throw new LiveBusyError({ ...liveInfo(clientId)!, viewers: others });
  // Timed for the start log: a stream being replaced must stop (and free the provider connection) first.
  const stopStartedAt = Date.now();
  const hadStream = current !== null;
  await stopLiveSession(others > 0 ? "Taken over by another device" : "Switched to another channel");
  const stopMs = hadStream ? Date.now() - stopStartedAt : null;

  const entry = await openSession(channel, new Map(), (e) => addViewer(e, clientId), format, true, Date.now(), stopMs);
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
 *
 * A channel watched before is analysed for a short time only (SHORT_ANALYSIS_US). If ffmpeg then fails to start
 * for lack of a stream's details, the channel is opened again with full analysis, which it keeps from then on.
 *
 * Besides the HLS renditions, ffmpeg writes the same stream as one MPEG-TS stream (TsFanout). It returns once the
 * starting viewer's `format` can be played.
 */
async function openSession<T>(
  channel: { id: number; name: string },
  viewers: Current["viewers"],
  onCreated: (entry: Current) => T,
  format: LiveFormat,
  retry = true,
  firstStartedAt = Date.now(),
  /** How long stopping the stream this one replaces took (for the start log), or null if there was none. */
  stopMs: number | null = null,
): Promise<{ entry: Current; result: T }> {
  const initialViewers = new Map(viewers);
  const layout = liveLayout(channel.id);
  const parser = createTrackParser();
  const known = channelAudio.get(channel.id)?.tracks;
  const shortAnalysis = !!known?.length && !needsFullAnalysis.has(channel.id);
  let missingParameters = false;
  let stderrTail = "";
  const learnTracks = (tracks: ParsedTracks) => {
    // A short analysis may end before an audio track's details (codec, channel layout) show: keep the saved ones.
    const audio = shortAnalysis
      ? tracks.audio.map((t) => {
          const before = known?.find((k) => k.index === t.index && k.language === t.language);
          return before ? { ...t, codec: t.codec || before.codec, channels: t.channels || before.channels } : t;
        })
      : tracks.audio;
    channelAudio.saveTracks(channel.id, audio);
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
  const reopen = () => openSession(channel, initialViewers, onCreated, format, false, firstStartedAt, stopMs);
  const tsStream = new TsFanout();
  let started = false;
  let analysedAt: number | null = null;
  const session = new HlsSession(
    "live",
    [
      ...(shortAnalysis ? ["-analyzeduration", SHORT_ANALYSIS_US] : []),
      // The server reads the provider (reconnecting as ffmpeg would) and passes it on without repeats.
      "-f", "mpegts",
      "-i", "pipe:0",
    ],
    layout,
    (s, error) => {
      if (current?.session === s) current = null;
      void s.stop(`Live stream ended${error ? `: ${error}` : ""}`);
    },
    {
      // The live stream is the only connection to the provider, so learn the channel's tracks from it.
      onStderr: (chunk) => {
        // With the previous chunk's end, so a message split between chunks is still found.
        if (MISSING_PARAMETERS.test(stderrTail + chunk)) missingParameters = true;
        stderrTail = chunk.slice(-200);
        const tracks = parser.push(chunk);
        if (!tracks) return;
        analysedAt = Date.now();
        learnTracks(tracks);
        if (!tracksChanged()) return;
        // Wrong renditions: don't wait for their first segments. The wait below then fails and opens it again.
        if (!started && retry) void session.stop(AUDIO_CHANGED);
        else if (started) void restartLive(channel.id).catch((err) => console.error("[live] restart failed:", err));
      },
      stdoutOutput: { args: liveTsOutputArgs(layout.audio.map((a) => a.index)), stream: tsStream },
      stdinInput: new ProviderInput(streamUrl(channel.id), `channel ${channel.id}`),
    },
  );
  const entry: Current = { session, channelId: channel.id, channelName: channel.name, viewers };
  current = entry;
  const result = onCreated(entry);
  session.start();
  try {
    await waitForFormat(session, format);
  } catch (err) {
    // ffmpeg has exited, so all of its output has been read.
    const tracks = parser.finish();
    if (tracks) learnTracks(tracks);
    if (current === entry) current = null;
    await session.stop("Failed to start live stream");
    if (shortAnalysis && missingParameters) {
      console.log(`[live] channel ${channel.id}: too little analysed to start; starting again with full analysis`);
      needsFullAnalysis.add(channel.id);
      return openSession(channel, initialViewers, onCreated, format, retry, firstStartedAt, stopMs);
    }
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
  const answeredAt = Date.now();
  // The log waits for the HLS playlists too, to compare both formats.
  session.waitForPlaylist().then(
    () => logStartup({ channelId: channel.id, session, startedAt: firstStartedAt, analysedAt, answeredAt, format, restarted: !retry, stopMs, shortAnalysis }),
    () => {},
  );
  return { entry, result };
}

/**
 * Logs how long a live start took, to see where the time goes: stopping the stream it replaces ("stopped
 * previous": ffmpeg exiting frees the provider connection), then, from the new ffmpeg's start, connecting to the
 * provider and analysing the stream ("analysed"), the MPEG-TS stream's first keyframe (players of `streamUrl` can
 * start) and the first segment of every playlist completing (HLS players can start). "waited" is the whole wait of
 * the viewer's request, in its format. The first video segment's length shows how far past the target the first
 * keyframe after it came.
 */
function logStartup(s: {
  channelId: number;
  session: HlsSession;
  startedAt: number;
  analysedAt: number | null;
  answeredAt: number;
  format: LiveFormat;
  restarted: boolean;
  stopMs: number | null;
  shortAnalysis: boolean;
}): void {
  const secs = (ms: number) => `${(ms / 1000).toFixed(1)} s`;
  let firstSegment = "?";
  try {
    const m = /#EXTINF:([\d.]+)/.exec(fs.readFileSync(path.join(s.session.dir, MAIN_PLAYLIST), "utf8"));
    if (m) firstSegment = `${Number(m[1]).toFixed(1)} s`;
  } catch {
    // Only informational.
  }
  const since = (at: number | null | undefined) => (at == null ? "?" : secs(at - s.startedAt));
  const stopped = s.stopMs === null ? "" : `stopped previous ${secs(s.stopMs)}, `;
  const note = s.restarted ? " (opened twice: the times include the first attempt)" : "";
  console.log(
    `[live] channel ${s.channelId} started: ${stopped}analysed ${since(s.analysedAt)} (${s.shortAnalysis ? "short" : "full"}), ` +
      `first keyframe ${since(s.session.tsStream?.firstKeyframeAt)}, playlists ready ${since(Date.now())}, ` +
      `first segment ${firstSegment}; waited ${secs((s.stopMs ?? 0) + s.answeredAt - s.startedAt)} (${s.format})${note}`,
  );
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
  await openSession({ id: old.channelId, name: old.channelName }, old.viewers, () => undefined, "hls");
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
