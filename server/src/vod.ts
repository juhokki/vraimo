import fs from "node:fs";
import path from "node:path";
import readline from "node:readline";
import { spawn, type ChildProcess } from "node:child_process";
import type { Response } from "express";
import { config } from "./config.js";
import { recordings, type Recording } from "./db.js";
import { terminateFfmpeg } from "./ffmpegProcess.js";
import {
  fileLayout,
  MAIN_PLAYLIST,
  MASTER_PLAYLIST,
  masterPlaylist,
  probeMedia,
  RENDITION_FILE_PATTERN,
  renditionOutputArgs,
  type ProbedMedia,
} from "./renditions.js";

const VOD_ROOT = path.join(config.dataDir, "vod");
const PLAYLIST = MAIN_PLAYLIST;
const SEGMENT_SECONDS = 6;
const TS_PACKET = 188;
// Gap or jump in video timestamps that marks a stream reconnect inside the recording.
const DISCONTINUITY_SECONDS = 10;

const ffprobePath =
  config.ffprobePath ??
  (path.dirname(config.ffmpegPath) === "."
    ? "ffprobe"
    : path.join(path.dirname(config.ffmpegPath), path.basename(config.ffmpegPath).replace(/ffmpeg/i, "ffprobe")));

const vodDir = (id: number) => path.join(VOD_ROOT, String(id));
// Converted recordings have a master playlist (audio renditions); direct ones just the byte-range playlist.
export const vodPlaylistUrl = (id: number) =>
  `/api/vod/${id}/${fs.existsSync(path.join(vodDir(id), MASTER_PLAYLIST)) ? MASTER_PLAYLIST : PLAYLIST}`;
// Written into every prepared VOD; earlier ones (one audio track, no subtitles) count as unprepared and are
// prepared again the next time they're played.
const VERSION_FILE = "layout-v2";
export const isPrepared = (id: number) =>
  fs.existsSync(path.join(vodDir(id), PLAYLIST)) && fs.existsSync(path.join(vodDir(id), VERSION_FILE));

const queue: number[] = [];
let current: { id: number; child: ChildProcess | null; cancelled: boolean } | null = null;
let stopped = false;

export function enqueuePrepare(id: number, urgent = false): void {
  if (stopped || isPrepared(id) || current?.id === id) return;
  const i = queue.indexOf(id);
  if (i >= 0) {
    if (!urgent) return;
    queue.splice(i, 1);
  }
  if (urgent) queue.unshift(id);
  else queue.push(id);
  void runQueue();
}

async function runQueue(): Promise<void> {
  if (current) return;
  while (queue.length && !stopped) {
    const id = queue.shift()!;
    const rec = recordings.get(id);
    if (!rec || rec.status !== "completed" || !fs.existsSync(rec.filePath) || isPrepared(id)) continue;
    current = { id, child: null, cancelled: false };
    const started = Date.now();
    try {
      const mode = await prepare(rec);
      if (!current.cancelled) console.log(`[vod ${id}] prepared (${mode}) in ${Math.round((Date.now() - started) / 1000)}s`);
    } catch (err) {
      if (!current.cancelled) console.error(`[vod ${id}] preparation failed:`, err instanceof Error ? err.message : err);
      fs.rmSync(`${vodDir(id)}.tmp`, { recursive: true, force: true });
    }
    current = null;
  }
}

function run(cmd: string, args: string[], onLine?: (line: string) => void): Promise<string> {
  return new Promise((resolve, reject) => {
    const child = spawn(cmd, args, { stdio: ["ignore", "pipe", "pipe"], windowsHide: true });
    if (current) current.child = child;
    let stdout = "";
    let stderr = "";
    if (onLine) readline.createInterface({ input: child.stdout! }).on("line", onLine);
    else child.stdout!.on("data", (c: Buffer) => (stdout += c.toString()));
    child.stderr!.on("data", (c: Buffer) => (stderr = (stderr + c.toString()).slice(-1000)));
    child.on("error", reject);
    child.on("close", (code) => {
      if (current?.cancelled) reject(new Error("cancelled"));
      else if (code === 0) resolve(stdout);
      else reject(new Error(stderr.trim().split(/\r?\n/).pop() || `${path.basename(cmd)} exited with code ${code}`));
    });
  });
}

async function prepare(rec: Recording): Promise<"direct" | "converted"> {
  const finalDir = vodDir(rec.id);
  const tmpDir = `${finalDir}.tmp`;
  fs.rmSync(tmpDir, { recursive: true, force: true });
  fs.mkdirSync(tmpDir, { recursive: true });

  const media = await probeMedia(rec.filePath);
  let playlist: string | null = null;
  try {
    if (canPlayDirectly(media)) playlist = await buildByteRangePlaylist(rec);
  } catch (err) {
    if (current?.cancelled) throw err;
    console.warn(`[vod ${rec.id}] direct playback check failed, converting instead:`, err instanceof Error ? err.message : err);
  }

  if (playlist) fs.writeFileSync(path.join(tmpDir, PLAYLIST), playlist);
  else await convert(rec.filePath, tmpDir, media);
  fs.writeFileSync(path.join(tmpDir, VERSION_FILE), "");

  fs.rmSync(finalDir, { recursive: true, force: true });
  fs.renameSync(tmpDir, finalDir);
  return playlist ? "direct" : "converted";
}

/**
 * Players can play H.264 with one AAC/MP3 audio track straight from the original MPEG-TS bytes (any subtitles come
 * along). Several audio tracks need renditions: players take only the first audio track of muxed segments.
 */
function canPlayDirectly(media: ProbedMedia): boolean {
  const audioOk = media.audio.length === 0 || (media.audio.length === 1 && ["aac", "mp3"].includes(media.audio[0].codec));
  return media.video?.codec === "h264" && audioOk;
}

interface Segment {
  offset: number;
  start: number;
  maxPts: number;
  discontinuity: boolean;
}

// Builds an HLS VOD playlist whose segments are byte ranges of the original file, cut at video keyframes.
async function buildByteRangePlaylist(rec: Recording): Promise<string | null> {
  const segments: Segment[] = [];
  let prevPts: number | null = null;
  let pendingDiscontinuity = false;
  let misaligned = false;

  await run(
    ffprobePath,
    ["-v", "error", "-select_streams", "v:0", "-show_entries", "packet=pts_time,pos,flags", "-of", "csv=p=0", rec.filePath],
    (line) => {
      const [ptsStr, posStr, flags = ""] = line.split(",");
      const pts = Number(ptsStr);
      const pos = Number(posStr);
      if (!Number.isFinite(pts) || !Number.isFinite(pos)) return;
      if (pos % TS_PACKET !== 0) misaligned = true;
      if (prevPts !== null && Math.abs(pts - prevPts) > DISCONTINUITY_SECONDS) pendingDiscontinuity = true;
      prevPts = pts;

      const cur = segments[segments.length - 1];
      const isKey = flags.startsWith("K");
      if (isKey && (!cur || pendingDiscontinuity || pts - cur.start >= SEGMENT_SECONDS)) {
        segments.push({ offset: cur ? pos : 0, start: pts, maxPts: pts, discontinuity: !!cur && pendingDiscontinuity });
        pendingDiscontinuity = false;
      } else if (cur && !pendingDiscontinuity) {
        cur.maxPts = Math.max(cur.maxPts, pts);
      }
    },
  );
  if (misaligned || segments.length === 0) return null;

  const fileSize = fs.statSync(rec.filePath).size;
  const uri = `/api/recordings/${rec.id}/file`;
  const entries: string[] = [];
  let target = 1;
  segments.forEach((seg, i) => {
    const next = segments[i + 1];
    const length = (next ? next.offset : fileSize) - seg.offset;
    const duration = next && !next.discontinuity ? next.start - seg.start : seg.maxPts - seg.start + 0.04;
    const d = Math.max(duration, 0.04);
    target = Math.max(target, Math.ceil(d));
    if (seg.discontinuity) entries.push("#EXT-X-DISCONTINUITY");
    entries.push(`#EXTINF:${d.toFixed(3)},`, `#EXT-X-BYTERANGE:${length}@${seg.offset}`, uri);
  });

  return [
    "#EXTM3U",
    "#EXT-X-VERSION:4",
    `#EXT-X-TARGETDURATION:${target}`,
    "#EXT-X-MEDIA-SEQUENCE:0",
    "#EXT-X-PLAYLIST-TYPE:VOD",
    ...entries,
    "#EXT-X-ENDLIST",
    "",
  ].join("\n");
}

/** Converts into the rendition layout (renditions.ts): copied video and subtitles, every audio track as AAC. */
async function convert(file: string, dir: string, media: ProbedMedia): Promise<void> {
  const layout = fileLayout(media);
  await run(config.ffmpegPath, [
    "-hide_banner", "-loglevel", "error", "-nostdin",
    "-i", `file:${file}`,
    ...renditionOutputArgs(dir, layout.audio.map((t) => t.index), "all"),
  ]);
  fs.writeFileSync(path.join(dir, MASTER_PLAYLIST), masterPlaylist(layout));
}

async function cancelCurrent(id?: number): Promise<void> {
  const job = current;
  if (!job || (id !== undefined && job.id !== id)) return;
  job.cancelled = true;
  if (job.child) terminateFfmpeg(job.child);
  while (current === job) await new Promise((r) => setTimeout(r, 50));
}

export async function removeVod(id: number): Promise<void> {
  const i = queue.indexOf(id);
  if (i >= 0) queue.splice(i, 1);
  await cancelCurrent(id);
  fs.rmSync(vodDir(id), { recursive: true, force: true });
  fs.rmSync(`${vodDir(id)}.tmp`, { recursive: true, force: true });
}

// Disk space taken by prepared playback files (converted recordings), in bytes.
export function vodCacheBytes(): number {
  let total = 0;
  const walk = (dir: string) => {
    let entries: fs.Dirent[];
    try {
      entries = fs.readdirSync(dir, { withFileTypes: true });
    } catch {
      return;
    }
    for (const e of entries) {
      const full = path.join(dir, e.name);
      if (e.isDirectory()) walk(full);
      else {
        try {
          total += fs.statSync(full).size;
        } catch {}
      }
    }
  };
  walk(VOD_ROOT);
  return total;
}

export function serveVodFile(rawId: string, file: string, res: Response): void {
  const id = Number(rawId);
  if (!Number.isInteger(id) || id <= 0 || !(file === MASTER_PLAYLIST || RENDITION_FILE_PATTERN.test(file)) || !isPrepared(id)) {
    res.status(404).json({ error: "Not found" });
    return;
  }
  const isPlaylist = file.endsWith(".m3u8");
  res.setHeader("Content-Type", isPlaylist ? "application/vnd.apple.mpegurl" : "video/mp2t");
  res.setHeader("Cache-Control", isPlaylist ? "no-cache" : "private, max-age=86400");
  res.sendFile(path.join(vodDir(id), file), (err) => {
    if (err && !res.headersSent) res.status(404).json({ error: "Not found" });
  });
}

export function initVod(): void {
  fs.mkdirSync(VOD_ROOT, { recursive: true });
  for (const name of fs.readdirSync(VOD_ROOT)) {
    if (name.endsWith(".tmp")) fs.rmSync(path.join(VOD_ROOT, name), { recursive: true, force: true });
  }
}

export async function stopVod(): Promise<void> {
  stopped = true;
  queue.length = 0;
  await cancelCurrent();
}
