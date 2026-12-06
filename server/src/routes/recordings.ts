import fs from "node:fs";
import path from "node:path";
import { Router } from "express";
import { z } from "zod";
import { config } from "../config.js";
import { recordingEvents, recordings, type Recording } from "../db.js";
import { HttpError } from "../http.js";
import { PlaybackError, startPlayback, stopPlaybackForRecording } from "../playback.js";
import { removeVod } from "../vod.js";
import { partialPath } from "../recorder.js";
import { probeMedia } from "../renditions.js";
import { PLAYER_SUBTITLE_CODECS } from "../tracks.js";

const router = Router();

function currentSize(filePath: string, inProgress: boolean): number {
  try {
    return fs.statSync(inProgress ? partialPath(filePath) : filePath).size;
  } catch {
    return 0;
  }
}

const withFileInfo = (r: Recording) => ({
  ...r,
  fileName: path.basename(r.filePath),
  sizeBytes: currentSize(r.filePath, r.status === "recording") || r.sizeBytes,
});

function getOr404(rawId: string): Recording {
  const recording = recordings.get(z.coerce.number().int().positive().parse(rawId));
  if (!recording) throw new HttpError(404, "Recording not found");
  return recording;
}

router.get("/", (_req, res) => {
  res.json(recordings.list().map(withFileInfo));
});

router.get("/:id", (req, res) => {
  res.json(withFileInfo(getOr404(req.params.id)));
});

// The recording's audio tracks and the subtitle tracks players can draw (spec PLY-09), numbered like the playback
// stream's renditions and subtitle streams. Players choose among them on the device.
router.get("/:id/tracks", async (req, res) => {
  const recording = getOr404(req.params.id);
  const file = recording.status === "recording" ? partialPath(recording.filePath) : recording.filePath;
  if (!fs.existsSync(file)) throw new HttpError(404, "Recording file not found");
  try {
    const media = await probeMedia(file);
    res.json({ audio: media.audio, subtitles: media.subtitles.filter((t) => PLAYER_SUBTITLE_CODECS.has(t.codec)) });
  } catch (err) {
    throw new HttpError(500, `Could not read the recording: ${err instanceof Error ? err.message : String(err)}`);
  }
});

// Full event history (starts, reconnects, stalls, throughput, errors), oldest first.
router.get("/:id/events", (req, res) => {
  res.json(recordingEvents.list(getOr404(req.params.id).id));
});

// Original file with HTTP range support; direct-play playlists reference byte ranges of it.
router.get("/:id/file", (req, res) => {
  const recording = getOr404(req.params.id);
  const file = path.resolve(recording.filePath);
  if (recording.status !== "completed" || !file.startsWith(path.resolve(config.saveFolder) + path.sep)) {
    throw new HttpError(404, "Recording file not available");
  }
  res.setHeader("Content-Type", "video/mp2t");
  res.sendFile(file, (err) => {
    if (err && !res.headersSent) res.status(404).json({ error: "Recording file not found" });
  });
});

router.post("/:id/play", async (req, res) => {
  const recording = getOr404(req.params.id);
  if (recording.status === "failed") throw new HttpError(409, "Recording failed and cannot be played");
  try {
    res.json(await startPlayback(recording));
  } catch (err) {
    if (err instanceof PlaybackError) throw new HttpError(409, err.message);
    throw err;
  }
});

router.delete("/:id", async (req, res) => {
  const recording = getOr404(req.params.id);
  if (recording.status === "recording") {
    throw new HttpError(409, "Recording is in progress; stop it from Schedules first");
  }
  const root = path.resolve(config.saveFolder) + path.sep;
  const file = path.resolve(recording.filePath);
  if (!file.startsWith(root)) throw new HttpError(409, "Recording file is outside the save folder");

  // Windows cannot delete a file that a playback ffmpeg still has open.
  await stopPlaybackForRecording(recording.id, "Recording deleted");
  await removeVod(recording.id);
  try {
    fs.rmSync(file, { force: true });
    fs.rmSync(partialPath(file), { force: true });
  } catch (err) {
    console.error(`Failed to delete ${file}:`, err);
    throw new HttpError(500, "Could not delete the recording file");
  }
  try {
    // Remove the per-title folder once it is empty; fails harmlessly otherwise.
    if (path.dirname(file) + path.sep !== root) fs.rmdirSync(path.dirname(file));
  } catch {}
  recordings.remove(recording.id);
  res.status(204).end();
});

export default router;
