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

export interface EpgProgramme {
  title: string;
  description: string;
  start: string;
  end: string;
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

export interface LiveStatus {
  recordingActive: boolean;
  recordingChannelId: number | null;
  recordingId: number | null;
  recording: {
    recordingId: number;
    channelId: number;
    scheduleId: number;
    title: string;
    startTime: string;
    endTime: string;
  } | null;
  liveChannelId: number | null;
}

export interface ScheduleDefaults {
  title: string;
  start: Date;
  durationMinutes: number;
}
