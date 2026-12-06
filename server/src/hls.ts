import fs from "node:fs";
import path from "node:path";
import { randomUUID } from "node:crypto";
import { spawn, type ChildProcess } from "node:child_process";
import type { Response } from "express";
import { config } from "./config.js";
import { terminateFfmpeg } from "./ffmpegProcess.js";
import {
  layoutPlaylists,
  MAIN_PLAYLIST,
  MASTER_PLAYLIST,
  masterPlaylist,
  RENDITION_FILE_PATTERN,
  renditionOutputArgs,
  type RenditionLayout,
} from "./renditions.js";

export type HlsKind = "live" | "playback";

const MAX_TOMBSTONES = 50;

const sessions = new Map<string, HlsSession>();
// Remembers why recently stopped sessions ended, so players get a meaningful 410.
const tombstones = new Map<string, string>();

// At "info" level ffmpeg ends with summary lines, so pick the last line that reads like an error.
function lastErrorLine(stderr: string): string | undefined {
  const lines = stderr.trim().split(/\r?\n/).filter(Boolean);
  const isError = /error|failed|invalid|refused|timed out|not found|unable|denied|server returned|\b[45]\d\d\b/i;
  return [...lines].reverse().find((l) => isError.test(l)) ?? lines.pop();
}

/**
 * An ffmpeg converting a live channel or a recording into HLS with one audio rendition per audio track (see
 * renditions.ts). Live keeps a sliding window; playback of a recording lists every segment.
 */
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
    /** Audio renditions and codecs; `codecs` may be filled in once the stream reports its video (live). */
    readonly layout: RenditionLayout,
    private onUnexpectedExit?: (session: HlsSession, error: string | null) => void,
    private options: {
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
    const { onStderr } = this.options;
    const output = renditionOutputArgs(this.dir, this.layout.audio.map((a) => a.index), this.kind === "live" ? "live" : "all");
    const logArgs = onStderr ? ["-loglevel", "info", "-nostats"] : ["-loglevel", "error"];
    const args = ["-hide_banner", ...logArgs, "-nostdin", ...this.inputArgs, ...output];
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

  /**
   * Stops ffmpeg and waits for it to exit, force-killing it if needed: a leftover live process would keep
   * holding the provider's only connection, and a playback one following a recording would hold up its
   * finalization until -rw_timeout.
   */
  private async killChild(): Promise<void> {
    if (!this.child) return;
    terminateFfmpeg(this.child);
    await this.exited;
  }

  /** Waits until every playlist exists, so the master handed to players lists only playlists they can load. */
  async waitForPlaylist(timeoutMs = 20_000): Promise<void> {
    const files = layoutPlaylists(this.layout).map((f) => path.join(this.dir, f));
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (files.every((f) => fs.existsSync(f))) return;
      if (!this.child) throw new Error(this.exitError ?? "Stream ended before playback could start");
      await new Promise((r) => setTimeout(r, 250));
    }
    throw new Error("Timed out waiting for stream");
  }

  /**
   * Ends a growing stream where it is: stops ffmpeg and closes its playlists, so players keep playing what was
   * converted and end there instead of losing the session. The last, unfinished segments are dropped. Returns
   * false when there is nothing playable (the caller should stop it instead).
   */
  async finish(): Promise<boolean> {
    if (!sessions.has(this.id)) return false;
    this.stopping = true;
    await this.killChild();
    let playable = false;
    for (const name of layoutPlaylists(this.layout)) {
      const file = path.join(this.dir, name);
      const lines = fs.existsSync(file) ? fs.readFileSync(file, "utf8").split(/\r?\n/) : [];
      // ffmpeg lists a segment only once it is complete; anything after the last listed one may be cut off.
      let last = -1;
      lines.forEach((l, i) => l.trim().endsWith(".ts") && (last = i));
      if (last < 0) continue;
      if (name === MAIN_PLAYLIST) playable = true;
      if (lines.some((l) => l.trim() === "#EXT-X-ENDLIST")) continue;
      fs.writeFileSync(file, [...lines.slice(0, last + 1), "#EXT-X-ENDLIST", ""].join("\n"));
    }
    return playable;
  }

  async stop(reason: string): Promise<void> {
    if (!sessions.has(this.id)) return;
    this.stopping = true;
    sessions.delete(this.id);
    tombstones.set(this.id, reason);
    if (tombstones.size > MAX_TOMBSTONES) tombstones.delete(tombstones.keys().next().value!);
    await this.killChild();
    fs.rmSync(this.dir, { recursive: true, force: true });
  }
}

/** Serves a session's file; the master is built per request, carrying `viewer` into its playlist URIs (live keep-alive). */
export function serveHlsFile(sessionId: string, file: string, res: Response, viewer?: string): void {
  const session = sessions.get(sessionId);
  if (!session) {
    const reason = tombstones.get(sessionId);
    if (reason) res.status(410).json({ error: reason });
    else res.status(404).json({ error: "Stream not found" });
    return;
  }
  session.lastAccess = Date.now();
  if (file === MASTER_PLAYLIST) {
    res.setHeader("Content-Type", "application/vnd.apple.mpegurl");
    res.setHeader("Cache-Control", "no-cache, no-store");
    res.send(masterPlaylist(session.layout, viewer ? `?viewer=${encodeURIComponent(viewer)}` : ""));
    return;
  }
  if (!RENDITION_FILE_PATTERN.test(file)) {
    res.status(404).json({ error: "Not found" });
    return;
  }
  const isPlaylist = file.endsWith(".m3u8");
  res.setHeader("Content-Type", isPlaylist ? "application/vnd.apple.mpegurl" : "video/mp2t");
  res.setHeader("Cache-Control", isPlaylist ? "no-cache, no-store" : "private, max-age=3600");
  res.sendFile(path.join(session.dir, file), (err) => {
    if (err && !res.headersSent) res.status(404).json({ error: "Not found" });
  });
}

export const playlistUrl = (session: HlsSession) => `/api/hls/${session.id}/${MASTER_PLAYLIST}`;

export function resetHlsDirs(): void {
  for (const kind of ["live", "playback"] as const) {
    fs.rmSync(path.join(config.dataDir, kind), { recursive: true, force: true });
  }
}

export async function stopAllHls(reason: string): Promise<void> {
  await Promise.all([...sessions.values()].map((s) => s.stop(reason)));
}
