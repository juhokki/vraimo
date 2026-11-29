import { HlsSession, playlistUrl } from "./hls.js";
import { isRecording } from "./scheduler.js";
import { streamUrl } from "./xtream.js";

const IDLE_TIMEOUT_MS = 60_000;

let current: { session: HlsSession; channelId: number } | null = null;

export class LiveConflictError extends Error {}

export async function startLive(channelId: number): Promise<{ sessionId: string; playlistUrl: string }> {
  if (isRecording()) throw new LiveConflictError("A recording is in progress; live TV is unavailable");
  if (current?.channelId === channelId && current.session.running) {
    return { sessionId: current.session.id, playlistUrl: playlistUrl(current.session) };
  }
  await stopLive("Switched to another channel");

  const session = new HlsSession(
    "live",
    [
      "-rw_timeout", "15000000",
      "-reconnect", "1",
      "-reconnect_streamed", "1",
      "-reconnect_on_network_error", "1",
      "-reconnect_delay_max", "10",
      "-i", streamUrl(channelId),
    ],
    (s, error) => {
      if (current?.session === s) current = null;
      void s.stop(`Live stream ended${error ? `: ${error}` : ""}`);
    },
  );
  current = { session, channelId };
  session.start();
  try {
    await session.waitForPlaylist();
  } catch (err) {
    if (current?.session === session) current = null;
    await session.stop("Failed to start live stream");
    throw err;
  }
  return { sessionId: session.id, playlistUrl: playlistUrl(session) };
}

export async function stopLive(reason: string, sessionId?: string): Promise<void> {
  if (!current || (sessionId && current.session.id !== sessionId)) return;
  const { session } = current;
  current = null;
  await session.stop(reason);
}

export function liveChannelId(): number | null {
  return current?.channelId ?? null;
}

setInterval(() => {
  if (current && Date.now() - current.session.lastAccess > IDLE_TIMEOUT_MS) {
    console.log(`[live] stopping idle session for channel ${current.channelId}`);
    void stopLive("Stopped: no viewers");
  }
}, 10_000).unref();
