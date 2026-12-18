import type {
  Category,
  Channel,
  ChannelAudio,
  ChannelSubtitles,
  EpgProgramme,
  LiveStatus,
  NowNext,
  PlaybackSession,
  Recording,
  RecordingStorage,
  RecordingTracks,
  Schedule,
  ScheduleInput,
  StreamSession,
} from "./types";

export class ApiError extends Error {
  constructor(
    public status: number,
    message: string,
    /** Parsed JSON error body, e.g. { error, details: { code } }. */
    public body: unknown = null,
  ) {
    super(message);
  }
}

const CLIENT_ID_KEY = "vraimo.clientId";
let memoryClientId: string | null = null;

// crypto.randomUUID() needs a secure context (HTTPS/localhost); the app is often opened over plain HTTP on a LAN.
function uuidV4(): string {
  const b = crypto.getRandomValues(new Uint8Array(16));
  b[6] = (b[6] & 0x0f) | 0x40;
  b[8] = (b[8] & 0x3f) | 0x80;
  const h = [...b].map((x) => x.toString(16).padStart(2, "0")).join("");
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

/** Stable id of this browser, so the server can tell this device apart from others (e.g. after a reload). */
export function clientId(): string {
  try {
    let id = localStorage.getItem(CLIENT_ID_KEY);
    if (!id) {
      id = uuidV4();
      localStorage.setItem(CLIENT_ID_KEY, id);
    }
    return id;
  } catch {
    // Storage unavailable (private mode etc.): stable for this page load only.
    return (memoryClientId ??= uuidV4());
  }
}

async function request<T>(url: string, init?: RequestInit): Promise<T> {
  const headers: Record<string, string> = { "X-Client-Id": clientId() };
  if (init?.body) headers["Content-Type"] = "application/json";
  const res = await fetch(url, { ...init, headers });
  if (!res.ok) {
    const body = (await res.json().catch(() => null)) as { error?: string } | null;
    throw new ApiError(res.status, body?.error ?? `Request failed (${res.status})`, body);
  }
  return res.status === 204 ? (undefined as T) : ((await res.json()) as T);
}

export const api = {
  categories: () => request<Category[]>("/api/categories"),
  channels: (params: { categoryId?: string } = {}) => {
    const q = new URLSearchParams();
    if (params.categoryId) q.set("categoryId", params.categoryId);
    return request<Channel[]>(`/api/channels?${q}`);
  },
  channel: (id: number) => request<Channel>(`/api/channels/${id}`),
  channelAudio: (id: number) => request<ChannelAudio>(`/api/channels/${id}/audio`),
  /** Saves audio and/or subtitle preferences at once (one stream restart). Omit a key to leave it unchanged. */
  setChannelTracks: (id: number, tracks: { audio?: number; subtitles?: number | null }) =>
    request<void>(`/api/channels/${id}/tracks`, { method: "PUT", body: JSON.stringify(tracks) }),
  channelSubtitles: (id: number) => request<ChannelSubtitles>(`/api/channels/${id}/subtitles`),
  schedules: () => request<Schedule[]>("/api/schedules"),
  createSchedule: (input: ScheduleInput) =>
    request<Schedule>("/api/schedules", { method: "POST", body: JSON.stringify(input) }),
  updateSchedule: (id: number, input: ScheduleInput) =>
    request<Schedule>(`/api/schedules/${id}`, { method: "PUT", body: JSON.stringify(input) }),
  deleteSchedule: (id: number) => request<void>(`/api/schedules/${id}`, { method: "DELETE" }),
  recordings: () => request<Recording[]>("/api/recordings"),
  recordingStorage: () => request<RecordingStorage>("/api/recordings/storage"),
  recording: (id: number) => request<Recording>(`/api/recordings/${id}`),
  /** The recording's audio and subtitle tracks, for the player's settings (spec PLY-09). */
  recordingTracks: (id: number) => request<RecordingTracks>(`/api/recordings/${id}/tracks`),
  deleteRecording: (id: number) => request<void>(`/api/recordings/${id}`, { method: "DELETE" }),
  playRecording: (id: number) => request<PlaybackSession>(`/api/recordings/${id}/play`, { method: "POST" }),
  epg: (channelId: number) => request<EpgProgramme[]>(`/api/epg/${channelId}`),
  epgBatch: (ids: number[]) => request<Record<string, EpgProgramme[]>>(`/api/epg?ids=${ids.join(",")}`),
  nowNext: (ids: number[]) => request<Record<string, NowNext>>(`/api/epg/now-next?ids=${ids.join(",")}`),
  favoriteCategories: () => request<string[]>("/api/favorites/categories"),
  addFavoriteCategory: (id: string) =>
    request<void>(`/api/favorites/categories/${encodeURIComponent(id)}`, { method: "PUT" }),
  removeFavoriteCategory: (id: string) =>
    request<void>(`/api/favorites/categories/${encodeURIComponent(id)}`, { method: "DELETE" }),
  liveStatus: () => request<LiveStatus>("/api/live/status"),
  startLive: (channelId: number, options: { takeover?: boolean; replaces?: string } = {}) =>
    request<StreamSession>(`/api/live/${channelId}`, { method: "POST", body: JSON.stringify(options) }),
  /** `keepalive` lets the request finish while the page unloads. */
  stopLive: (sessionId: string, keepalive = false) =>
    request<void>(`/api/live/${sessionId}`, { method: "DELETE", keepalive }),
};
