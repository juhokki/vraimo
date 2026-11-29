import fs from "node:fs";
import type { Recording } from "./db.js";
import { HlsSession, playlistUrl } from "./hls.js";
import { partialPath } from "./recorder.js";
import { enqueuePrepare, isPrepared, vodPlaylistUrl } from "./vod.js";

const MAX_SESSIONS = 3;
const IDLE_TIMEOUT_MS = 30 * 60_000;

interface Entry {
  session: HlsSession;
  inProgress: boolean;
}

const entries = new Map<number, Entry>();

export class PlaybackError extends Error {}

export async function startPlayback(
  recording: Recording,
): Promise<{ sessionId: string; playlistUrl: string; inProgress: boolean }> {
  const inProgress = recording.status === "recording";
  const source = inProgress ? partialPath(recording.filePath) : recording.filePath;
  if (!fs.existsSync(source) || fs.statSync(source).size === 0) {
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
  const session = new HlsSession("playback", input, (s, error) => {
    // A clean exit means conversion finished; keep serving the segments.
    if (error) {
      if (entries.get(recording.id)?.session === s) entries.delete(recording.id);
      void s.stop(`Playback failed: ${error}`);
    }
  });
  entries.set(recording.id, { session, inProgress });
  session.start();
  try {
    await session.waitForPlaylist();
  } catch (err) {
    await stopPlaybackForRecording(recording.id, "Failed to start playback");
    throw new PlaybackError(err instanceof Error ? err.message : String(err));
  }
  return { sessionId: session.id, playlistUrl: playlistUrl(session), inProgress };
}

export async function stopPlaybackForRecording(recordingId: number, reason: string): Promise<void> {
  const entry = entries.get(recordingId);
  if (!entry) return;
  entries.delete(recordingId);
  await entry.session.stop(reason);
}

setInterval(() => {
  for (const [id, { session }] of entries) {
    if (Date.now() - session.lastAccess > IDLE_TIMEOUT_MS) void stopPlaybackForRecording(id, "Stopped: idle");
  }
}, 60_000).unref();
