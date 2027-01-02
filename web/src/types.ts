export interface Category {
  id: string;
  name: string;
}

export interface Channel {
  id: number;
  name: string;
  logo: string | null;
  categoryId: string | null;
}

export type ScheduleStatus = "scheduled" | "recording" | "completed" | "failed" | "cancelled";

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

export interface ScheduleInput {
  channelId: number;
  title?: string;
  startTime: string;
  durationMinutes: number;
}

export type RecordingStatus = "recording" | "completed" | "failed";

export interface Recording {
  id: number;
  scheduleId: number | null;
  channelName: string;
  title: string;
  filePath: string;
  fileName: string;
  startedAt: string;
  endedAt: string | null;
  status: RecordingStatus;
  retryCount: number;
  error: string | null;
  sizeBytes: number;
}

/** GET /api/recordings/storage */
export interface RecordingStorage {
  saveFolder: string;
  /** Disk holding the save folder; null when the server can't read it. */
  disk: { totalBytes: number; freeBytes: number } | null;
  recordings: {
    count: number;
    completed: number;
    failed: number;
    inProgress: number;
    totalBytes: number;
    totalSeconds: number;
  };
  playbackCacheBytes: number;
  /** Average data rate of finished recordings; null until there is enough to measure. */
  bytesPerHour: number | null;
  upcoming: { count: number; minutes: number; estimatedBytes: number | null };
}

/** The programme's IMDb match, when the server found one (server EPG-06). */
export interface ImdbRating {
  id: string;
  rating: number;
  votes: number;
}

export interface EpgProgramme {
  title: string;
  description: string;
  start: string;
  end: string;
  imdb?: ImdbRating;
}

export interface NowNext {
  now: EpgProgramme | null;
  next: EpgProgramme | null;
}

export interface StreamSession {
  sessionId: string;
  playlistUrl: string;
}

export interface PlaybackSession extends StreamSession {
  inProgress: boolean;
}

export interface AudioTrack {
  /** Position among the channel's audio streams. */
  index: number;
  /** ISO 639-2 code, e.g. "fin"; null when the broadcaster gives none. */
  language: string | null;
  codec: string;
  /** Channel layout, e.g. "stereo" or "5.1(side)". */
  channels: string;
  flags: string[];
}

export interface SubtitleTrack {
  /** Position among the channel's subtitle streams. */
  index: number;
  language: string | null;
  codec: string;
  flags: string[];
}

/** A recording's audio tracks and the subtitle tracks players can draw (GET /api/recordings/:id/tracks). */
export interface RecordingTracks {
  audio: AudioTrack[];
  subtitles: SubtitleTrack[];
}

export interface ChannelSubtitles {
  /** Subtitle tracks players can draw; null until the channel has been watched. */
  tracks: SubtitleTrack[] | null;
  /** Selected track, or null when subtitles are off. */
  selected: number | null;
  /** A preference has been saved for this channel ("off" counts). */
  chosen: boolean;
}

export interface ChannelAudio {
  /** Known once the channel has been watched; null before that. */
  tracks: AudioTrack[] | null;
  /** Track used for live TV and recordings. */
  selected: number;
  /** A preference has been saved for this channel (otherwise the default track is in use). */
  chosen: boolean;
}

export interface LiveInfo {
  channelId: number;
  channelName: string;
  /** Devices watching the live stream, including this one. */
  viewers: number;
  /** Devices watching other than this browser. */
  others: number;
  /** Whether this browser has a player on the stream (possibly a leftover from a reload). */
  watching: boolean;
}

export interface LiveStatus {
  recordingActive: boolean;
  recordingChannelId: number | null;
  recordingId: number | null;
  recording: {
    recordingId: number;
    channelId: number;
    channelName: string;
    scheduleId: number;
    title: string;
    startTime: string;
    endTime: string;
  } | null;
  liveChannelId: number | null;
  live: LiveInfo | null;
  /** Schedules that are upcoming or being recorded; missing from older servers. */
  activeSchedules?: number;
}

export interface ScheduleDefaults {
  title: string;
  start: Date;
  durationMinutes: number;
}
