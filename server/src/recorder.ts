import fs from "node:fs";
import path from "node:path";
import { spawn, type ChildProcess } from "node:child_process";
import { knownAudioTracks, resolveAudioIndex } from "./tracks.js";
import { config } from "./config.js";
import { recordings, schedules, type Recording, type Schedule } from "./db.js";
import { finishPlaybackForRecording } from "./playback.js";
import { enqueuePrepare } from "./vod.js";
import { streamUrl } from "./xtream.js";
import { recLog, recLogFile } from "./recLog.js";

const STALL_TIMEOUT_MS = 30_000;
const BACKOFF_MS = [2_000, 5_000, 10_000, 15_000, 30_000];
const STABLE_RUN_MS = 60_000;
const END_GRACE_MS = 2_000;
const THROUGHPUT_LOG_MS = 5 * 60_000;

export type StopReason = "end" | "cancel" | "shutdown";

export const partialPath = (filePath: string) => `${filePath}.partial`;

const RESERVED_WIN_NAMES = /^(con|prn|aux|nul|com[0-9]|lpt[0-9])$/i;

export function sanitizeName(input: string): string {
  let name = input
    .replace(/[<>:"/\\|?*\x00-\x1f]/g, "")
    .replace(/\s+/g, " ")
    .replace(/\.{2,}/g, ".")
    .trim()
    .replace(/^[.\s]+|[.\s]+$/g, "")
    .slice(0, 80)
    .trim();
  if (RESERVED_WIN_NAMES.test(name)) name = `_${name}`;
  return name || "Recording";
}

function formatStamp(iso: string): string {
  const d = new Date(iso);
  const p = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}${p(d.getMinutes())}`;
}

export function buildFilePath(schedule: Schedule): string {
  const title = sanitizeName(schedule.title);
  const dir = path.resolve(config.saveFolder, title);
  const root = path.resolve(config.saveFolder) + path.sep;
  if (!dir.startsWith(root)) throw new Error("Resolved recording path escapes save folder");
  fs.mkdirSync(dir, { recursive: true });
  const base = `${title} - ${formatStamp(schedule.startTime)}`;
  let candidate = path.join(dir, `${base}.ts`);
  for (let i = 2; fs.existsSync(candidate) || fs.existsSync(partialPath(candidate)); i++) {
    candidate = path.join(dir, `${base} (${i}).ts`);
  }
  return candidate;
}

function fileSize(p: string): number {
  try {
    return fs.statSync(p).size;
  } catch {
    return 0;
  }
}

// Renames the .partial file and marks recording + schedule finished; used live and during startup recovery.
export async function finalizeRecording(
  recording: Recording,
  scheduleStatus?: "cancelled",
  error?: string | null,
): Promise<void> {
  // Windows cannot rename a file another process (playback ffmpeg) has open.
  await finishPlaybackForRecording(recording.id);
  const partial = partialPath(recording.filePath);
  if (fs.existsSync(partial)) {
    try {
      fs.renameSync(partial, recording.filePath);
    } catch (err) {
      recLog(recording.id, "error", `Failed to rename ${partial}: ${err instanceof Error ? err.message : String(err)}`);
    }
  }
  const size = fileSize(fs.existsSync(recording.filePath) ? recording.filePath : partial);
  const ok = size > 0;
  if (!ok) fs.rmSync(recording.filePath, { force: true });
  const finalError = ok ? null : (error ?? "No data received from stream");
  recordings.update(recording.id, {
    status: ok ? "completed" : "failed",
    endedAt: new Date().toISOString(),
    sizeBytes: size,
    error: ok ? null : finalError,
  });
  if (recording.scheduleId != null) {
    const status = scheduleStatus ?? (ok ? "completed" : "failed");
    // A completed schedule has done its job (the recording is listed under Recordings); failed and
    // cancelled ones stay so their outcome can be seen.
    if (status === "completed") schedules.remove(recording.scheduleId);
    else schedules.setStatus(recording.scheduleId, status, finalError);
  }
  recLog(
    recording.id,
    ok ? "info" : "error",
    ok ? `Finalized: ${(size / 1024 ** 2).toFixed(1)} MB` : `Failed: ${finalError}`,
  );
  if (ok) enqueuePrepare(recording.id);
}

export class RecordingSession {
  private child: ChildProcess | null = null;
  private out: fs.WriteStream;
  private stopReason: StopReason | null = null;
  private lastDataAt = Date.now();
  private runStartedAt = 0;
  private attempt = 0;
  private retryCount: number;
  private stderrTail = "";
  private lastError: string | null = null;
  private endTimer: NodeJS.Timeout | null = null;
  private retryTimer: NodeJS.Timeout | null = null;
  private watchdog: NodeJS.Timeout | null = null;
  private bytesSinceReport = 0;
  private lastReportAt = Date.now();
  private gotDataThisRun = false;
  readonly done: Promise<void>;
  private resolveDone!: () => void;

  constructor(
    private schedule: Schedule,
    private recording: Recording,
  ) {
    this.retryCount = recording.retryCount;
    this.out = fs.createWriteStream(partialPath(recording.filePath), { flags: "a" });
    this.out.on("error", (err) => {
      this.lastError = `Write error: ${err.message}`;
      recLog(recording.id, "error", this.lastError);
      void this.stop("end");
    });
    this.done = new Promise((r) => (this.resolveDone = r));
  }

  get scheduleId(): number {
    return this.schedule.id;
  }

  get recordingId(): number {
    return this.recording.id;
  }

  get channelId(): number {
    return this.schedule.channelId;
  }

  start(): void {
    const msLeft = new Date(this.schedule.endTime).getTime() - Date.now();
    this.endTimer = setTimeout(() => void this.stop("end"), Math.max(0, msLeft));
    recLog(this.recording.id, "info", `Session started for "${this.schedule.title}" until ${this.schedule.endTime}`);
    this.lastReportAt = Date.now();
    this.watchdog = setInterval(() => {
      this.checkStall();
      this.reportThroughput();
    }, 5_000);
    this.spawnFfmpeg();
  }

  stop(reason: StopReason): Promise<void> {
    if (!this.stopReason) {
      this.stopReason = reason;
      if (this.retryTimer) clearTimeout(this.retryTimer);
      if (this.child) this.child.kill();
      else void this.finish();
    }
    return this.done;
  }

  // Decided once per recording so changing the channel's track mid-recording (or a reconnect) can't mix tracks in one file.
  private audioMap: string | null = null;

  private spawnFfmpeg(): void {
    if (this.stopReason) return;
    // Known audio layout: keep only the channel's selected track. Unknown (never watched): keep every track, as before.
    this.audioMap ??= knownAudioTracks(this.schedule.channelId)?.length
      ? `0:a:${resolveAudioIndex(this.schedule.channelId)}?`
      : "0:a?";
    const args = [
      "-hide_banner",
      "-loglevel", "warning",
      "-nostdin",
      "-rw_timeout", "15000000",
      "-reconnect", "1",
      "-reconnect_streamed", "1",
      "-reconnect_on_network_error", "1",
      "-reconnect_delay_max", "10",
      "-i", streamUrl(this.schedule.channelId),
      "-map", "0:v?",
      "-map", this.audioMap,
      // DVB subtitles and teletext are kept as-is for players like Plex and VLC.
      "-map", "0:s?",
      "-c", "copy",
      "-f", "mpegts",
      "pipe:1",
    ];
    this.stderrTail = "";
    this.gotDataThisRun = false;
    this.runStartedAt = Date.now();
    this.lastDataAt = Date.now();
    const child = spawn(config.ffmpegPath, args, { stdio: ["ignore", "pipe", "pipe"], windowsHide: true });
    this.child = child;
    recLog(this.recording.id, "info", `ffmpeg started (pid ${child.pid ?? "?"}, retries so far ${this.retryCount})`);

    child.stdout!.on("data", (chunk: Buffer) => {
      const gap = Date.now() - this.lastDataAt;
      this.lastDataAt = Date.now();
      this.bytesSinceReport += chunk.length;
      if (!this.gotDataThisRun) {
        this.gotDataThisRun = true;
        recLog(this.recording.id, "info", `Receiving data (${((Date.now() - this.runStartedAt) / 1000).toFixed(1)} s after start)`);
      } else if (gap > 10_000) {
        recLog(this.recording.id, "warn", `Data resumed after ${(gap / 1000).toFixed(1)} s without data`);
      }
      if (this.lastError) {
        this.lastError = null;
        recordings.update(this.recording.id, { error: null });
      }
    });
    child.stdout!.pipe(this.out, { end: false });
    child.stderr!.on("data", (chunk: Buffer) => {
      const text = chunk.toString();
      this.stderrTail = (this.stderrTail + text).slice(-2000);
      for (const line of text.split(/\r?\n/)) if (line.trim()) recLogFile(this.recording.id, `ffmpeg: ${line.trim()}`);
    });
    let spawnError: string | null = null;
    let exited = false;
    const handleExit = (code: number | null, signal: NodeJS.Signals | null) => {
      if (exited) return;
      exited = true;
      child.stdout?.unpipe(this.out);
      this.child = null;
      const ranFor = ((Date.now() - this.runStartedAt) / 1000).toFixed(0);
      recLog(
        this.recording.id,
        this.stopReason ? "info" : "warn",
        `ffmpeg exited (code ${code ?? "null"}, signal ${signal ?? "none"}) after ${ranFor} s` +
          (this.stopReason ? ` (stop: ${this.stopReason})` : ""),
      );
      if (!this.stopReason) {
        const tail = this.stderrTail.trim().split(/\r?\n/).slice(-3).join(" | ");
        this.lastError = spawnError ?? (tail || `ffmpeg exited (code ${code ?? "null"}, signal ${signal ?? "none"})`);
      }
      this.onExit();
    };
    child.on("error", (err) => {
      spawnError = `ffmpeg failed to start: ${err.message}`;
      // 'close' is not guaranteed after a spawn failure.
      if (child.pid === undefined) handleExit(null, null);
    });
    child.on("close", handleExit);
  }

  private onExit(): void {
    const endMs = new Date(this.schedule.endTime).getTime();
    if (this.stopReason || Date.now() >= endMs - END_GRACE_MS) {
      void this.finish();
      return;
    }
    if (Date.now() - this.runStartedAt > STABLE_RUN_MS) this.attempt = 0;
    const delay = Math.min(BACKOFF_MS[Math.min(this.attempt, BACKOFF_MS.length - 1)], Math.max(0, endMs - Date.now()));
    this.attempt++;
    this.retryCount++;
    recordings.update(this.recording.id, { retryCount: this.retryCount, error: this.lastError });
    recLog(this.recording.id, "warn", `Stream broke (${this.lastError}); retry #${this.retryCount} in ${delay} ms`);
    this.retryTimer = setTimeout(() => this.spawnFfmpeg(), delay);
  }

  private checkStall(): void {
    if (this.child && Date.now() - this.lastDataAt > STALL_TIMEOUT_MS) {
      recLog(this.recording.id, "warn", `No data for ${STALL_TIMEOUT_MS / 1000} s, restarting ffmpeg`);
      this.stderrTail += "\nStalled: no data received";
      this.child.kill();
    }
  }

  // Periodic rate check: a feed that is connected but slower than real time shows up here.
  private reportThroughput(): void {
    const elapsed = Date.now() - this.lastReportAt;
    if (elapsed < THROUGHPUT_LOG_MS) return;
    const mbit = (this.bytesSinceReport * 8) / (elapsed / 1000) / 1e6;
    const mb = (this.bytesSinceReport / 1024 ** 2).toFixed(1);
    recLog(this.recording.id, "info", `${mb} MB in last ${(elapsed / 60_000).toFixed(1)} min (${mbit.toFixed(2)} Mbit/s)`);
    this.bytesSinceReport = 0;
    this.lastReportAt = Date.now();
  }

  private async finish(): Promise<void> {
    if (this.endTimer) clearTimeout(this.endTimer);
    if (this.retryTimer) clearTimeout(this.retryTimer);
    if (this.watchdog) clearInterval(this.watchdog);
    await new Promise<void>((r) => this.out.end(r));
    if (this.stopReason === "shutdown") {
      // Leave .partial in place so startup recovery can resume or finalize it.
      recordings.update(this.recording.id, {
        retryCount: this.retryCount,
        sizeBytes: fileSize(partialPath(this.recording.filePath)),
      });
    } else {
      recordings.update(this.recording.id, { retryCount: this.retryCount });
      const rec = recordings.get(this.recording.id)!;
      await finalizeRecording(rec, this.stopReason === "cancel" ? "cancelled" : undefined, this.lastError);
      recLog(this.recording.id, "info", `Session finished (${this.stopReason ?? "end"}): ${rec.filePath}`);
    }
    this.resolveDone();
  }
}
