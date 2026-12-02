import { spawn } from "node:child_process";
import { config } from "./config.js";
import { recordings, schedules, type Recording, type Schedule } from "./db.js";
import { RECORDING_STARTED, stopLiveSession } from "./live.js";
import { buildFilePath, finalizeRecording, RecordingSession } from "./recorder.js";
import { recLog } from "./recLog.js";

const TICK_MS = 5_000;

// Provider allows a single connection, so at most one session is active.
let active: RecordingSession | null = null;
let starting = false;
let timer: NodeJS.Timeout | null = null;
let shuttingDown = false;

export function isRecording(): boolean {
  return active !== null || starting;
}

export function activeRecording(): {
  recordingId: number;
  channelId: number;
  channelName: string;
  scheduleId: number;
  title: string;
  startTime: string;
  endTime: string;
} | null {
  if (!active) return null;
  const schedule = schedules.get(active.scheduleId);
  if (!schedule) return null;
  return {
    recordingId: active.recordingId,
    channelId: active.channelId,
    channelName: schedule.channelName,
    scheduleId: schedule.id,
    title: schedule.title,
    startTime: schedule.startTime,
    endTime: schedule.endTime,
  };
}

async function startSession(schedule: Schedule, existing?: Recording): Promise<void> {
  starting = true;
  try {
    await stopLiveSession(RECORDING_STARTED);
    let recording = existing;
    if (!recording) {
      recording = recordings.create({
        scheduleId: schedule.id,
        channelName: schedule.channelName,
        title: schedule.title,
        filePath: buildFilePath(schedule),
      });
    }
    schedules.setStatus(schedule.id, "recording");
    const session = new RecordingSession(schedule, recording);
    active = session;
    console.log(`[sched ${schedule.id}] recording "${schedule.title}" -> ${recording.filePath}`);
    session.start();
    void session.done.then(() => {
      if (active === session) active = null;
      tick();
    });
  } finally {
    starting = false;
  }
}

function tick(): void {
  if (shuttingDown) return;
  const nowIso = new Date().toISOString();
  for (const s of schedules.byStatus("scheduled")) {
    if (s.endTime <= nowIso) {
      schedules.setStatus(s.id, "failed", "Missed: server was not running or another recording was active");
    }
  }
  if (isRecording()) return;
  const due = schedules.byStatus("scheduled").find((s) => s.startTime <= nowIso && s.endTime > nowIso);
  if (due) {
    startSession(due).catch((err) => {
      schedules.setStatus(due.id, "failed", err instanceof Error ? err.message : String(err));
    });
  }
}

async function recover(): Promise<void> {
  const nowIso = new Date().toISOString();
  for (const rec of recordings.byStatus("recording")) {
    const schedule = rec.scheduleId != null ? schedules.get(rec.scheduleId) : undefined;
    if (schedule && schedule.status === "recording" && schedule.endTime > nowIso && !active) {
      recLog(rec.id, "warn", "Resuming after server restart");
      await startSession(schedule, rec);
    } else {
      await finalizeRecording(rec, schedule?.status === "cancelled" ? "cancelled" : undefined, "Interrupted by server restart");
    }
  }
  for (const s of schedules.byStatus("recording")) {
    if (active?.scheduleId === s.id) continue;
    if (s.endTime > nowIso) schedules.setStatus(s.id, "scheduled");
    else schedules.setStatus(s.id, "failed", "Interrupted by server restart");
  }
}

export async function startScheduler(): Promise<void> {
  await recover();
  tick();
  timer = setInterval(tick, TICK_MS);
}

export async function cancelSchedule(scheduleId: number): Promise<void> {
  if (active?.scheduleId === scheduleId) {
    await active.stop("cancel");
  }
}

export async function stopScheduler(): Promise<void> {
  shuttingDown = true;
  if (timer) clearInterval(timer);
  if (active) await active.stop("shutdown");
  active = null;
}

export function checkFfmpeg(): void {
  const child = spawn(config.ffmpegPath, ["-version"], { stdio: "ignore", windowsHide: true });
  child.on("error", () => console.warn(`WARNING: ffmpeg not found at "${config.ffmpegPath}". Recordings will fail.`));
}
