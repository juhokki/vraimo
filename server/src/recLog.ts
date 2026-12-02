import fs from "node:fs";
import path from "node:path";
import { config } from "./config.js";
import { recordingEvents, type EventLevel } from "./db.js";

const MAX_LOG_BYTES = 20 * 1024 * 1024;
const logDir = path.join(config.dataDir, "logs");
const logFile = path.join(logDir, "recorder.log");
fs.mkdirSync(logDir, { recursive: true });

// Keeps one previous file (recorder.log.1) so the log can't grow without bound.
function rotateIfLarge(): void {
  try {
    if (fs.statSync(logFile).size < MAX_LOG_BYTES) return;
    fs.renameSync(logFile, `${logFile}.1`);
  } catch {}
}

function writeLine(line: string): void {
  try {
    rotateIfLarge();
    fs.appendFileSync(logFile, `${new Date().toISOString()} ${line}\n`);
  } catch (err) {
    console.error("[recLog] could not write log file:", err);
  }
}

/** Log file only: for noisy detail such as ffmpeg's stderr. */
export function recLogFile(recordingId: number, message: string): void {
  writeLine(`[rec ${recordingId}] ${message}`);
}

/** Console, log file and the recording's event history. */
export function recLog(recordingId: number, level: EventLevel, message: string): void {
  const line = `[rec ${recordingId}] ${message}`;
  if (level === "error") console.error(line);
  else if (level === "warn") console.warn(line);
  else console.log(line);
  writeLine(`${level.toUpperCase()} ${line}`);
  try {
    recordingEvents.add(recordingId, level, message);
  } catch (err) {
    console.error("[recLog] could not save event:", err);
  }
}
