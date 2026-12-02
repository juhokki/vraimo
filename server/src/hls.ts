import fs from "node:fs";
import path from "node:path";
import { randomUUID } from "node:crypto";
import { spawn, type ChildProcess } from "node:child_process";
import type { Response } from "express";
import { config } from "./config.js";

export type HlsKind = "live" | "playback";

const PLAYLIST = "index.m3u8";
const FILE_PATTERN = /^(index\.m3u8|seg_\d{5}\.ts)$/;
const MAX_TOMBSTONES = 50;

const sessions = new Map<string, HlsSession>();
// Remembers why recently stopped sessions ended, so players get a meaningful 410.
const tombstones = new Map<string, string>();

/** Video is copied untouched unless the caller re-encodes it (e.g. subtitles burned in). */
const COPY_VIDEO = ["-map", "0:v:0?", "-c:v", "copy"];

const outputArgs = (kind: HlsKind, dir: string, audioIndex: number, videoArgs: string[]) => [
  ...videoArgs,
  "-map", `0:a:${audioIndex}?`,
  "-c:a", "aac",
  "-ac", "2",
  "-b:a", "160k",
  "-f", "hls",
  "-hls_time", "4",
  ...(kind === "live"
    ? ["-hls_list_size", "6", "-hls_flags", "delete_segments"]
    : ["-hls_list_size", "0", "-hls_playlist_type", "event"]),
  "-hls_segment_filename", path.join(dir, "seg_%05d.ts"),
  path.join(dir, PLAYLIST),
];

// At "info" level ffmpeg ends with summary lines, so pick the last line that reads like an error.
function lastErrorLine(stderr: string): string | undefined {
  const lines = stderr.trim().split(/\r?\n/).filter(Boolean);
  const isError = /error|failed|invalid|refused|timed out|not found|unable|denied|server returned|\b[45]\d\d\b/i;
  return [...lines].reverse().find((l) => isError.test(l)) ?? lines.pop();
}

export class HlsSession {
  readonly id = randomUUID();
  readonly dir: string;
  lastAccess = Date.now();
  private child: ChildProcess | null = null;
  private exited: Promise<void> | null = null;
  private exitError: string | null = null;
  private stopping = false;

  constructor(
    readonly kind: HlsKind,
    private inputArgs: string[],
    private onUnexpectedExit?: (session: HlsSession, error: string | null) => void,
    private options: {
      /** Which input audio stream to keep (-map 0:a:N). */
      audioIndex?: number;
      /** Video mapping + codec options; defaults to copying the first video stream. */
      videoArgs?: string[];
      /** Receives ffmpeg's stderr; setting it raises the log level to "info" so input streams are listed. */
      onStderr?: (chunk: string) => void;
    } = {},
  ) {
    this.dir = path.join(config.dataDir, kind, this.id);
  }

  get running(): boolean {
    return this.child !== null;
  }

  start(): void {
    fs.mkdirSync(this.dir, { recursive: true });
    const { audioIndex = 0, videoArgs = COPY_VIDEO, onStderr } = this.options;
    const logArgs = onStderr ? ["-loglevel", "info", "-nostats"] : ["-loglevel", "error"];
    const args = ["-hide_banner", ...logArgs, "-nostdin", ...this.inputArgs, ...outputArgs(this.kind, this.dir, audioIndex, videoArgs)];
    const child = spawn(config.ffmpegPath, args, { stdio: ["ignore", "ignore", "pipe"], windowsHide: true });
    this.child = child;
    sessions.set(this.id, this);
    let stderr = "";
    child.stderr!.on("data", (c: Buffer) => {
      const text = c.toString();
      stderr = (stderr + text).slice(-4000);
      onStderr?.(text);
    });
    this.exited = new Promise((resolve) => {
      let done = false;
      const finish = (code: number | null, err?: Error) => {
        if (done) return;
        done = true;
        this.child = null;
        if (err) this.exitError = `ffmpeg failed to start: ${err.message}`;
        else if (code !== 0) this.exitError = lastErrorLine(stderr) || `ffmpeg exited with code ${code}`;
        if (!this.stopping) this.onUnexpectedExit?.(this, this.exitError);
        resolve();
      };
      child.on("error", (err) => child.pid === undefined && finish(null, err));
      child.on("close", (code) => finish(code));
    });
  }

  async waitForPlaylist(timeoutMs = 20_000): Promise<void> {
    const file = path.join(this.dir, PLAYLIST);
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (fs.existsSync(file)) return;
      if (!this.child) throw new Error(this.exitError ?? "Stream ended before playback could start");
      await new Promise((r) => setTimeout(r, 250));
    }
    throw new Error("Timed out waiting for stream");
  }

  /**
   * Ends a growing (event) stream where it is: stops ffmpeg and closes the playlist, so players keep
   * playing what was converted and end there instead of losing the session. The last, unfinished
   * segment is dropped. Returns false when there is nothing playable (the caller should stop it instead).
   */
  async finish(): Promise<boolean> {
    if (!sessions.has(this.id)) return false;
    this.stopping = true;
    this.child?.kill();
    await this.exited;
    const file = path.join(this.dir, PLAYLIST);
    const lines = fs.existsSync(file) ? fs.readFileSync(file, "utf8").split(/\r?\n/) : [];
    if (lines.some((l) => l.trim() === "#EXT-X-ENDLIST")) return true;
    // ffmpeg lists a segment only once it is complete; anything after the last listed one may be cut off.
    let last = -1;
    lines.forEach((l, i) => /^seg_\d{5}\.ts$/.test(l.trim()) && (last = i));
    if (last < 0) return false;
    fs.writeFileSync(file, [...lines.slice(0, last + 1), "#EXT-X-ENDLIST", ""].join("\n"));
    return true;
  }

  async stop(reason: string): Promise<void> {
    if (!sessions.has(this.id)) return;
    this.stopping = true;
    sessions.delete(this.id);
    tombstones.set(this.id, reason);
    if (tombstones.size > MAX_TOMBSTONES) tombstones.delete(tombstones.keys().next().value!);
    this.child?.kill();
    await this.exited;
    fs.rmSync(this.dir, { recursive: true, force: true });
  }
}

export function serveHlsFile(sessionId: string, file: string, res: Response): void {
  const session = sessions.get(sessionId);
  if (!session) {
    const reason = tombstones.get(sessionId);
    if (reason) res.status(410).json({ error: reason });
    else res.status(404).json({ error: "Stream not found" });
    return;
  }
  if (!FILE_PATTERN.test(file)) {
    res.status(404).json({ error: "Not found" });
    return;
  }
  session.lastAccess = Date.now();
  const isPlaylist = file === PLAYLIST;
  res.setHeader("Content-Type", isPlaylist ? "application/vnd.apple.mpegurl" : "video/mp2t");
  res.setHeader("Cache-Control", isPlaylist ? "no-cache, no-store" : "private, max-age=3600");
  res.sendFile(path.join(session.dir, file), (err) => {
    if (err && !res.headersSent) res.status(404).json({ error: "Not found" });
  });
}

export const playlistUrl = (session: HlsSession) => `/api/hls/${session.id}/${PLAYLIST}`;

export function resetHlsDirs(): void {
  for (const kind of ["live", "playback"] as const) {
    fs.rmSync(path.join(config.dataDir, kind), { recursive: true, force: true });
  }
}

export async function stopAllHls(reason: string): Promise<void> {
  await Promise.all([...sessions.values()].map((s) => s.stop(reason)));
}
