import fs from "node:fs";
import path from "node:path";
import Database from "better-sqlite3";
import type { AudioTrack, SubtitleTrack } from "./tracks.js";
import { config } from "./config.js";
import { providerKey } from "./xtream.js";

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
  /** Absolute path. Stored in the database relative to config.saveFolder. */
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
  CREATE TABLE IF NOT EXISTS recording_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    recordingId INTEGER NOT NULL REFERENCES recordings(id) ON DELETE CASCADE,
    at TEXT NOT NULL,
    level TEXT NOT NULL,
    message TEXT NOT NULL
  );
  CREATE INDEX IF NOT EXISTS idx_recording_events_recording ON recording_events(recordingId, id);
  CREATE TABLE IF NOT EXISTS favorite_categories (
    provider TEXT NOT NULL,
    categoryId TEXT NOT NULL,
    name TEXT,
    createdAt TEXT NOT NULL,
    PRIMARY KEY (provider, categoryId)
  );
  CREATE TABLE IF NOT EXISTS favorite_providers (
    provider TEXT PRIMARY KEY,
    seededAt TEXT NOT NULL
  );
  CREATE TABLE IF NOT EXISTS channel_subtitles (
    channelId INTEGER PRIMARY KEY,
    tracks TEXT,
    selectedIndex INTEGER,
    selectedLanguage TEXT,
    updatedAt TEXT NOT NULL
  );
  CREATE TABLE IF NOT EXISTS channel_audio (
    channelId INTEGER PRIMARY KEY,
    tracks TEXT,
    selectedIndex INTEGER,
    selectedLanguage TEXT,
    updatedAt TEXT NOT NULL
  );
`);

// Track tables gained "chosen": whether someone has saved a preference (subtitle "off" is a choice too).
for (const table of ["channel_audio", "channel_subtitles"]) {
  const columns = db.prepare(`PRAGMA table_info(${table})`).all() as { name: string }[];
  if (!columns.some((c) => c.name === "chosen")) {
    db.exec(`ALTER TABLE ${table} ADD COLUMN chosen INTEGER NOT NULL DEFAULT 0`);
    db.exec(`UPDATE ${table} SET chosen = 1 WHERE selectedIndex IS NOT NULL`);
  }
}

// Older versions kept the last stream error on successful recordings.
db.exec(`
  UPDATE recordings SET error = NULL WHERE status = 'completed' AND error IS NOT NULL;
`);
// Completed schedules are removed when their recording finishes; older versions kept them.
db.exec("DELETE FROM schedules WHERE status = 'completed'");

const now = () => new Date().toISOString();

// Favorite categories used to be bare provider category IDs. Assume they belong to the provider configured
// now; their names are filled in the next time the category list is resolved.
{
  const columns = db.prepare("PRAGMA table_info(favorite_categories)").all() as { name: string }[];
  if (!columns.some((c) => c.name === "provider")) {
    db.transaction(() => {
      db.exec(`
        ALTER TABLE favorite_categories RENAME TO favorite_categories_old;
        CREATE TABLE favorite_categories (
          provider TEXT NOT NULL,
          categoryId TEXT NOT NULL,
          name TEXT,
          createdAt TEXT NOT NULL,
          PRIMARY KEY (provider, categoryId)
        );
      `);
      db.prepare(
        "INSERT INTO favorite_categories (provider, categoryId, createdAt) SELECT ?, categoryId, createdAt FROM favorite_categories_old",
      ).run(providerKey);
      db.exec("DROP TABLE favorite_categories_old");
      db.prepare("INSERT OR IGNORE INTO favorite_providers (provider, seededAt) VALUES (?, ?)").run(providerKey, now());
    })();
  }
}

// Recording paths are stored relative to the save folder (with "/" separators), so the folder can
// move or be configured differently without breaking existing recordings.
const saveRoot = path.resolve(config.saveFolder);

function toStoredPath(absolute: string): string {
  const rel = path.relative(saveRoot, path.resolve(absolute));
  if (!rel || rel.startsWith("..") || path.isAbsolute(rel)) return absolute; // outside the save folder
  return rel.split(path.sep).join("/");
}

const toAbsolutePath = (stored: string): string => path.resolve(saveRoot, stored);
const looksAbsolute = (p: string) => path.isAbsolute(p) || /^[A-Za-z]:[\\/]/.test(p);
const fromRow = (row: Recording): Recording => ({ ...row, filePath: toAbsolutePath(row.filePath) });

// Older versions stored absolute paths. Convert them; if the save folder has moved since, look for
// the same "<title folder>/<file>" under the current save folder.
function migrateRecordingPaths(): void {
  const rows = db.prepare("SELECT id, filePath FROM recordings").all() as { id: number; filePath: string }[];
  const update = db.prepare("UPDATE recordings SET filePath = ? WHERE id = ?");
  db.transaction(() => {
    for (const { id, filePath } of rows) {
      if (!looksAbsolute(filePath)) continue;
      const stored = toStoredPath(filePath);
      if (stored !== filePath) {
        update.run(stored, id);
        continue;
      }
      const parts = filePath.split(/[\\/]+/).filter(Boolean);
      for (let n = Math.min(parts.length - 1, 3); n >= 1; n--) {
        const rel = parts.slice(-n).join("/");
        const abs = toAbsolutePath(rel);
        if (fs.existsSync(abs) || fs.existsSync(`${abs}.partial`)) {
          console.log(`[db] recording ${id} moved: ${filePath} -> ${abs}`);
          update.run(rel, id);
          break;
        }
      }
    }
  })();
}

migrateRecordingPaths();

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
  /** How many are upcoming or being recorded. */
  countActive(): number {
    return db.prepare("SELECT COUNT(*) FROM schedules WHERE status IN ('scheduled', 'recording')").pluck().get() as number;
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
    return (db.prepare("SELECT * FROM recordings ORDER BY startedAt DESC").all() as Recording[]).map(fromRow);
  },
  get(id: number): Recording | undefined {
    const row = db.prepare("SELECT * FROM recordings WHERE id = ?").get(id) as Recording | undefined;
    return row && fromRow(row);
  },
  byStatus(status: RecordingStatus): Recording[] {
    return (db.prepare("SELECT * FROM recordings WHERE status = ?").all(status) as Recording[]).map(fromRow);
  },
  create(r: Pick<Recording, "channelName" | "title" | "filePath"> & { scheduleId: number }): Recording {
    const info = db
      .prepare(
        `INSERT INTO recordings (scheduleId, channelName, title, filePath, startedAt, status)
         VALUES (@scheduleId, @channelName, @title, @filePath, @startedAt, 'recording')`,
      )
      .run({ ...r, filePath: toStoredPath(r.filePath), startedAt: now() });
    return this.get(Number(info.lastInsertRowid))!;
  },
  update(id: number, fields: Partial<Pick<Recording, "filePath" | "endedAt" | "status" | "retryCount" | "error" | "sizeBytes">>): void {
    if (fields.filePath !== undefined) fields = { ...fields, filePath: toStoredPath(fields.filePath) };
    const keys = Object.keys(fields) as (keyof typeof fields)[];
    if (keys.length === 0) return;
    const sets = keys.map((k) => `${k} = @${k}`).join(", ");
    db.prepare(`UPDATE recordings SET ${sets} WHERE id = @id`).run({ ...fields, id });
  },
  remove(id: number): void {
    db.prepare("DELETE FROM recordings WHERE id = ?").run(id);
  },
};

export type EventLevel = "info" | "warn" | "error";

export interface RecordingEvent {
  id: number;
  recordingId: number;
  at: string;
  level: EventLevel;
  message: string;
}

/** Append-only history of what happened during a recording (starts, reconnects, stalls, errors). */
export const recordingEvents = {
  add(recordingId: number, level: EventLevel, message: string): void {
    db.prepare("INSERT INTO recording_events (recordingId, at, level, message) VALUES (?, ?, ?, ?)").run(
      recordingId,
      now(),
      level,
      message,
    );
  },
  list(recordingId: number): RecordingEvent[] {
    return db.prepare("SELECT * FROM recording_events WHERE recordingId = ? ORDER BY id").all(recordingId) as RecordingEvent[];
  },
};

export interface ChannelAudio {
  /** Audio streams last seen on the channel (null until it has been watched). */
  tracks: AudioTrack[] | null;
  selectedIndex: number | null;
  selectedLanguage: string | null;
  /** A preference has been saved (otherwise the default is in use and the user may be asked). */
  chosen: boolean;
}

export const channelAudio = {
  get(channelId: number): ChannelAudio | undefined {
    const row = db.prepare("SELECT tracks, selectedIndex, selectedLanguage, chosen FROM channel_audio WHERE channelId = ?").get(channelId) as
      | { tracks: string | null; selectedIndex: number | null; selectedLanguage: string | null; chosen: number }
      | undefined;
    if (!row) return undefined;
    return { ...row, chosen: row.chosen === 1, tracks: row.tracks ? (JSON.parse(row.tracks) as AudioTrack[]) : null };
  },
  saveTracks(channelId: number, tracks: AudioTrack[]): void {
    db.prepare(
      `INSERT INTO channel_audio (channelId, tracks, updatedAt) VALUES (?, ?, ?)
       ON CONFLICT(channelId) DO UPDATE SET tracks = excluded.tracks, updatedAt = excluded.updatedAt`,
    ).run(channelId, JSON.stringify(tracks), now());
  },
  select(channelId: number, index: number, language: string | null): void {
    db.prepare(
      `INSERT INTO channel_audio (channelId, selectedIndex, selectedLanguage, chosen, updatedAt) VALUES (?, ?, ?, 1, ?)
       ON CONFLICT(channelId) DO UPDATE SET selectedIndex = excluded.selectedIndex,
         selectedLanguage = excluded.selectedLanguage, chosen = 1, updatedAt = excluded.updatedAt`,
    ).run(channelId, index, language, now());
  },
};

export interface ChannelSubtitles {
  /** Subtitle streams last seen on the channel (null until it has been watched). */
  tracks: SubtitleTrack[] | null;
  /** Shown by players on live TV (each device starts with it); null = off. */
  selectedIndex: number | null;
  selectedLanguage: string | null;
  /** A preference has been saved; "off" counts as a choice. */
  chosen: boolean;
}

export const channelSubtitles = {
  get(channelId: number): ChannelSubtitles | undefined {
    const row = db.prepare("SELECT tracks, selectedIndex, selectedLanguage, chosen FROM channel_subtitles WHERE channelId = ?").get(channelId) as
      | { tracks: string | null; selectedIndex: number | null; selectedLanguage: string | null; chosen: number }
      | undefined;
    if (!row) return undefined;
    return { ...row, chosen: row.chosen === 1, tracks: row.tracks ? (JSON.parse(row.tracks) as SubtitleTrack[]) : null };
  },
  saveTracks(channelId: number, tracks: SubtitleTrack[]): void {
    db.prepare(
      `INSERT INTO channel_subtitles (channelId, tracks, updatedAt) VALUES (?, ?, ?)
       ON CONFLICT(channelId) DO UPDATE SET tracks = excluded.tracks, updatedAt = excluded.updatedAt`,
    ).run(channelId, JSON.stringify(tracks), now());
  },
  /** index null turns subtitles off. */
  select(channelId: number, index: number | null, language: string | null): void {
    db.prepare(
      `INSERT INTO channel_subtitles (channelId, selectedIndex, selectedLanguage, chosen, updatedAt) VALUES (?, ?, ?, 1, ?)
       ON CONFLICT(channelId) DO UPDATE SET selectedIndex = excluded.selectedIndex,
         selectedLanguage = excluded.selectedLanguage, chosen = 1, updatedAt = excluded.updatedAt`,
    ).run(channelId, index, language, now());
  },
};

export interface FavoriteCategory {
  provider: string;
  categoryId: string;
  /** Category name when favorited; null for favorites from before names were stored. */
  name: string | null;
  createdAt: string;
}

export const favoriteCategories = {
  forProvider(provider: string): FavoriteCategory[] {
    return db
      .prepare("SELECT * FROM favorite_categories WHERE provider = ? ORDER BY createdAt")
      .all(provider) as FavoriteCategory[];
  },
  otherProviders(provider: string): FavoriteCategory[] {
    return db
      .prepare("SELECT * FROM favorite_categories WHERE provider != ? ORDER BY createdAt")
      .all(provider) as FavoriteCategory[];
  },
  add(provider: string, categoryId: string, name: string | null, createdAt = now()): void {
    db.prepare(
      `INSERT INTO favorite_categories (provider, categoryId, name, createdAt) VALUES (?, ?, ?, ?)
       ON CONFLICT(provider, categoryId) DO UPDATE SET name = COALESCE(excluded.name, name)`,
    ).run(provider, categoryId, name, createdAt);
  },
  /** Points a favorite at the category's current ID and name; drops it if that category is already a favorite. */
  relink(provider: string, oldId: string, newId: string, name: string): void {
    if (oldId !== newId) {
      const taken = db.prepare("SELECT 1 FROM favorite_categories WHERE provider = ? AND categoryId = ?").get(provider, newId);
      if (taken) {
        this.remove(provider, oldId);
        return;
      }
    }
    db.prepare("UPDATE favorite_categories SET categoryId = ?, name = ? WHERE provider = ? AND categoryId = ?").run(
      newId,
      name,
      provider,
      oldId,
    );
  },
  remove(provider: string, categoryId: string): void {
    db.prepare("DELETE FROM favorite_categories WHERE provider = ? AND categoryId = ?").run(provider, categoryId);
  },
  /** Whether this provider's favorites have been seeded from other providers' (done once per provider). */
  isSeeded(provider: string): boolean {
    return db.prepare("SELECT 1 FROM favorite_providers WHERE provider = ?").get(provider) !== undefined;
  },
  markSeeded(provider: string): void {
    db.prepare("INSERT OR IGNORE INTO favorite_providers (provider, seededAt) VALUES (?, ?)").run(provider, now());
  },
  transaction<T>(fn: () => T): T {
    return db.transaction(fn)();
  },
};

export function closeDb(): void {
  db.close();
}
