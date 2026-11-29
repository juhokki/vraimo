import path from "node:path";
import Database from "better-sqlite3";
import { config } from "./config.js";

export type ScheduleStatus = "scheduled" | "recording" | "completed" | "failed" | "cancelled";
export type RecordingStatus = "recording" | "completed" | "failed";

export interface Schedule {
  id: number;
  channelId: number;
  channelName: string;
  title: string;
  startTime: string;
  endTime: string;
  durationMinutes: number;
  status: ScheduleStatus;
  error: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface Recording {
  id: number;
  scheduleId: number | null;
  channelName: string;
  title: string;
  filePath: string;
  startedAt: string;
  endedAt: string | null;
  status: RecordingStatus;
  retryCount: number;
  error: string | null;
  sizeBytes: number;
}

const db = new Database(path.join(config.dataDir, "iptv-recorder.db"));
db.pragma("journal_mode = WAL");
db.pragma("foreign_keys = ON");

db.exec(`
  CREATE TABLE IF NOT EXISTS schedules (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    channelId INTEGER NOT NULL,
    channelName TEXT NOT NULL,
    title TEXT NOT NULL,
    startTime TEXT NOT NULL,
    endTime TEXT NOT NULL,
    durationMinutes INTEGER NOT NULL,
    status TEXT NOT NULL DEFAULT 'scheduled',
    error TEXT,
    createdAt TEXT NOT NULL,
    updatedAt TEXT NOT NULL
  );
  CREATE TABLE IF NOT EXISTS recordings (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    scheduleId INTEGER REFERENCES schedules(id) ON DELETE SET NULL,
    channelName TEXT NOT NULL,
    title TEXT NOT NULL,
    filePath TEXT NOT NULL,
    startedAt TEXT NOT NULL,
    endedAt TEXT,
    status TEXT NOT NULL,
    retryCount INTEGER NOT NULL DEFAULT 0,
    error TEXT,
    sizeBytes INTEGER NOT NULL DEFAULT 0
  );
  CREATE INDEX IF NOT EXISTS idx_schedules_status ON schedules(status);
  CREATE INDEX IF NOT EXISTS idx_recordings_schedule ON recordings(scheduleId);
`);

// Older versions kept the last stream error on successful recordings.
db.exec(`
  UPDATE recordings SET error = NULL WHERE status = 'completed' AND error IS NOT NULL;
  UPDATE schedules SET error = NULL WHERE status = 'completed' AND error IS NOT NULL;
`);

const now = () => new Date().toISOString();

export const schedules = {
  list(): Schedule[] {
    return db.prepare("SELECT * FROM schedules ORDER BY startTime DESC").all() as Schedule[];
  },
  get(id: number): Schedule | undefined {
    return db.prepare("SELECT * FROM schedules WHERE id = ?").get(id) as Schedule | undefined;
  },
  byStatus(status: ScheduleStatus): Schedule[] {
    return db.prepare("SELECT * FROM schedules WHERE status = ? ORDER BY startTime").all(status) as Schedule[];
  },
  findOverlap(startTime: string, endTime: string, excludeId?: number): Schedule | undefined {
    return db
      .prepare(
        `SELECT * FROM schedules
         WHERE status IN ('scheduled', 'recording') AND id != ?
           AND startTime < ? AND endTime > ?
         ORDER BY startTime LIMIT 1`,
      )
      .get(excludeId ?? -1, endTime, startTime) as Schedule | undefined;
  },
  create(s: Pick<Schedule, "channelId" | "channelName" | "title" | "startTime" | "endTime" | "durationMinutes">): Schedule {
    const ts = now();
    const info = db
      .prepare(
        `INSERT INTO schedules (channelId, channelName, title, startTime, endTime, durationMinutes, status, createdAt, updatedAt)
         VALUES (@channelId, @channelName, @title, @startTime, @endTime, @durationMinutes, 'scheduled', @ts, @ts)`,
      )
      .run({ ...s, ts });
    return this.get(Number(info.lastInsertRowid))!;
  },
  update(
    id: number,
    s: Pick<Schedule, "channelId" | "channelName" | "title" | "startTime" | "endTime" | "durationMinutes">,
  ): Schedule {
    db.prepare(
      `UPDATE schedules SET channelId = @channelId, channelName = @channelName, title = @title,
         startTime = @startTime, endTime = @endTime, durationMinutes = @durationMinutes, updatedAt = @ts
       WHERE id = @id`,
    ).run({ ...s, id, ts: now() });
    return this.get(id)!;
  },
  setStatus(id: number, status: ScheduleStatus, error: string | null = null): void {
    db.prepare("UPDATE schedules SET status = ?, error = ?, updatedAt = ? WHERE id = ?").run(status, error, now(), id);
  },
  remove(id: number): void {
    db.prepare("DELETE FROM schedules WHERE id = ?").run(id);
  },
};

export const recordings = {
  list(): Recording[] {
    return db.prepare("SELECT * FROM recordings ORDER BY startedAt DESC").all() as Recording[];
  },
  get(id: number): Recording | undefined {
    return db.prepare("SELECT * FROM recordings WHERE id = ?").get(id) as Recording | undefined;
  },
  byStatus(status: RecordingStatus): Recording[] {
    return db.prepare("SELECT * FROM recordings WHERE status = ?").all(status) as Recording[];
  },
  create(r: Pick<Recording, "channelName" | "title" | "filePath"> & { scheduleId: number }): Recording {
    const info = db
      .prepare(
        `INSERT INTO recordings (scheduleId, channelName, title, filePath, startedAt, status)
         VALUES (@scheduleId, @channelName, @title, @filePath, @startedAt, 'recording')`,
      )
      .run({ ...r, startedAt: now() });
    return this.get(Number(info.lastInsertRowid))!;
  },
  update(id: number, fields: Partial<Pick<Recording, "filePath" | "endedAt" | "status" | "retryCount" | "error" | "sizeBytes">>): void {
    const keys = Object.keys(fields) as (keyof typeof fields)[];
    if (keys.length === 0) return;
    const sets = keys.map((k) => `${k} = @${k}`).join(", ");
    db.prepare(`UPDATE recordings SET ${sets} WHERE id = @id`).run({ ...fields, id });
  },
  remove(id: number): void {
    db.prepare("DELETE FROM recordings WHERE id = ?").run(id);
  },
};

export function closeDb(): void {
  db.close();
}
