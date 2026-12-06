import fs from "node:fs";
import type { Recording } from "./db.js";
import { HlsSession, playlistUrl } from "./hls.js";
import { fileLayout, probeMedia } from "./renditions.js";
import { partialPath } from "./recorder.js";
import { enqueuePrepare, isPrepared, vodPlaylistUrl } from "./vod.js";

const MAX_SESSIONS = 3;
const IDLE_TIMEOUT_MS = 30 * 60_000;

interface Entry {
  session: HlsSession;
  inProgress: boolean;
  /** Resolves once the first playlist exists; concurrent requests for the same recording wait on it. */
  ready: Promise<void>;
}

const entries = new Map<number, Entry>();

export class PlaybackError extends Error {}

// A recording that has just started may not have written anything yet (e.g. a live viewer is sent to it
// the moment it takes over the connection): wait a little for the first data.
const FIRST_DATA_WAIT_MS = 20_000;

const hasData = (file: string) => fs.existsSync(file) && fs.statSync(file).size > 0;

async function waitForData(file: string, timeoutMs: number): Promise<boolean> {
  const deadline = Date.now() + timeoutMs;
  while (!hasData(file)) {
    if (Date.now() >= deadline) return false;
    await new Promise((r) => setTimeout(r, 500));
  }
  return true;
}

export async function startPlayback(
  recording: Recording,
): Promise<{ sessionId: string; playlistUrl: string; inProgress: boolean }> {
  const inProgress = recording.status === "recording";
  const source = inProgress ? partialPath(recording.filePath) : recording.filePath;
  if (!(inProgress ? await waitForData(source, FIRST_DATA_WAIT_MS) : hasData(source))) {
    throw new PlaybackError("Recording file not found or empty");
  }

  if (!inProgress) {
    if (isPrepared(recording.id)) {
      return { sessionId: `vod-${recording.id}`, playlistUrl: vodPlaylistUrl(recording.id), inProgress };
    }
    // Not prepared yet (older recording): prepare it for next time and convert on the fly for now.
    enqueuePrepare(recording.id, true);
  }

  const existing = entries.get(recording.id);
  if (existing && existing.inProgress === inProgress) {
    existing.session.lastAccess = Date.now();
    // It may still be starting (another client asked a moment ago): don't hand out a playlist that doesn't exist yet.
    await existing.ready;
    return { sessionId: existing.session.id, playlistUrl: playlistUrl(existing.session), inProgress };
  }
  if (existing) await stopPlaybackForRecording(recording.id, "Restarting playback");

  if (entries.size >= MAX_SESSIONS) {
    const [oldestId] = [...entries.entries()].sort((a, b) => a[1].session.lastAccess - b[1].session.lastAccess)[0];
    await stopPlaybackForRecording(oldestId, "Stopped: too many simultaneous playbacks");
  }

  // Long read timeout: the recorder may pause for over a minute while it reconnects a broken stream.
  const input = inProgress
    ? ["-follow", "1", "-rw_timeout", "180000000", "-i", `file:${source}`]
    : ["-i", `file:${source}`];
  // Every audio track as a rendition and the subtitles in the main segments, so players choose (spec PLY-09).
  let layout;
  try {
    layout = fileLayout(await probeMedia(source));
  } catch (err) {
    throw new PlaybackError(`Could not read the recording: ${err instanceof Error ? err.message : String(err)}`);
  }
  const session = new HlsSession("playback", input, layout, (s, error) => {
    // A clean exit means conversion finished; keep serving the segments.
    if (error) {
      if (entries.get(recording.id)?.session === s) entries.delete(recording.id);
      void s.stop(`Playback failed: ${error}`);
    }
  });
  session.start();
  const ready = session.waitForPlaylist().catch(async (err) => {
    await stopPlaybackForRecording(recording.id, "Failed to start playback");
    throw new PlaybackError(err instanceof Error ? err.message : String(err));
  });
  entries.set(recording.id, { session, inProgress, ready });
  await ready;
  return { sessionId: session.id, playlistUrl: playlistUrl(session), inProgress };
}

export async function stopPlaybackForRecording(recordingId: number, reason: string): Promise<void> {
  const entry = entries.get(recordingId);
  if (!entry) return;
  entries.delete(recordingId);
  await entry.session.stop(reason);
}

/**
 * The recording finished (or was stopped): its file must be released so it can be renamed, but viewers
 * should keep their place. Close the following session's playlist instead of dropping it; it keeps
 * being served (to new viewers too, until the prepared VOD takes over) until it goes idle.
 */
export async function finishPlaybackForRecording(recordingId: number): Promise<void> {
  const entry = entries.get(recordingId);
  if (!entry) return;
  if (entry.inProgress && (await entry.ready.then(() => true, () => false)) && (await entry.session.finish())) {
    entry.inProgress = false;
    return;
  }
  await stopPlaybackForRecording(recordingId, "Recording finished");
}

setInterval(() => {
  for (const [id, { session }] of entries) {
    if (Date.now() - session.lastAccess > IDLE_TIMEOUT_MS) void stopPlaybackForRecording(id, "Stopped: idle");
  }
}, 60_000).unref();
