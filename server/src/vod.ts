import fs from "node:fs";
import path from "node:path";
import readline from "node:readline";
import { spawn, type ChildProcess } from "node:child_process";
import type { Response } from "express";
import { config } from "./config.js";
import { recordings, type Recording } from "./db.js";

const VOD_ROOT = path.join(config.dataDir, "vod");
const PLAYLIST = "index.m3u8";
const FILE_PATTERN = /^(index\.m3u8|seg_\d{5}\.ts)$/;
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
export const vodPlaylistUrl = (id: number) => `/api/vod/${id}/${PLAYLIST}`;
export const isPrepared = (id: number) => fs.existsSync(path.join(vodDir(id), PLAYLIST));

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

  let playlist: string | null = null;
  try {
    if (await isBrowserCompatible(rec.filePath)) playlist = await buildByteRangePlaylist(rec);
  } catch (err) {
    if (current?.cancelled) throw err;
    console.warn(`[vod ${rec.id}] direct playback check failed, converting instead:`, err instanceof Error ? err.message : err);
  }

  if (playlist) fs.writeFileSync(path.join(tmpDir, PLAYLIST), playlist);
  else await convert(rec.filePath, tmpDir);

  fs.rmSync(finalDir, { recursive: true, force: true });
  fs.renameSync(tmpDir, finalDir);
  return playlist ? "direct" : "converted";
}

// Browsers (via hls.js) can play H.264 with AAC/MP3 audio straight from the original MPEG-TS bytes.
async function isBrowserCompatible(file: string): Promise<boolean> {
  const out = await run(ffprobePath, ["-v", "error", "-show_entries", "stream=codec_type,codec_name", "-of", "json", file]);
  const streams: { codec_type?: string; codec_name?: string }[] = JSON.parse(out).streams ?? [];
  const video = streams.find((s) => s.codec_type === "video");
  const audio = streams.find((s) => s.codec_type === "audio");
  return video?.codec_name === "h264" && (!audio || audio.codec_name === "aac" || audio.codec_name === "mp3");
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

async function convert(file: string, dir: string): Promise<void> {
  await run(config.ffmpegPath, [
    "-hide_banner", "-loglevel", "error", "-nostdin",
    "-i", `file:${file}`,
    "-map", "0:v:0?", "-map", "0:a:0?",
    "-c:v", "copy", "-c:a", "aac", "-ac", "2", "-b:a", "160k",
    "-f", "hls",
    "-hls_time", String(SEGMENT_SECONDS),
    "-hls_list_size", "0",
    "-hls_playlist_type", "vod",
    "-hls_segment_filename", path.join(dir, "seg_%05d.ts"),
    path.join(dir, PLAYLIST),
  ]);
}

async function cancelCurrent(id?: number): Promise<void> {
  const job = current;
  if (!job || (id !== undefined && job.id !== id)) return;
  job.cancelled = true;
  job.child?.kill();
  while (current === job) await new Promise((r) => setTimeout(r, 50));
}

export async function removeVod(id: number): Promise<void> {
  const i = queue.indexOf(id);
  if (i >= 0) queue.splice(i, 1);
  await cancelCurrent(id);
  fs.rmSync(vodDir(id), { recursive: true, force: true });
  fs.rmSync(`${vodDir(id)}.tmp`, { recursive: true, force: true });
}

export function serveVodFile(rawId: string, file: string, res: Response): void {
  const id = Number(rawId);
  if (!Number.isInteger(id) || id <= 0 || !FILE_PATTERN.test(file) || !isPrepared(id)) {
    res.status(404).json({ error: "Not found" });
    return;
  }
  const isPlaylist = file === PLAYLIST;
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
