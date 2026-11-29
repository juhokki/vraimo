import type {
  Category,
  Channel,
  EpgProgramme,
  LiveStatus,
  NowNext,
  PlaybackSession,
  Recording,
  Schedule,
  ScheduleInput,
  StreamSession,
} from "./types";

export class ApiError extends Error {
  constructor(
    public status: number,
    message: string,
  ) {
    super(message);
  }
}

async function request<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, {
    ...init,
    headers: init?.body ? { "Content-Type": "application/json" } : undefined,
  });
  if (!res.ok) {
    const body = await res.json().catch(() => null);
    throw new ApiError(res.status, body?.error ?? `Request failed (${res.status})`);
  }
  return res.status === 204 ? (undefined as T) : ((await res.json()) as T);
}

export const api = {
  categories: () => request<Category[]>("/api/categories"),
  channels: (params: { categoryId?: string; refresh?: boolean } = {}) => {
    const q = new URLSearchParams();
    if (params.categoryId) q.set("categoryId", params.categoryId);
    if (params.refresh) q.set("refresh", "true");
    return request<Channel[]>(`/api/channels?${q}`);
  },
  channel: (id: number) => request<Channel>(`/api/channels/${id}`),
  schedules: () => request<Schedule[]>("/api/schedules"),
  createSchedule: (input: ScheduleInput) =>
    request<Schedule>("/api/schedules", { method: "POST", body: JSON.stringify(input) }),
  updateSchedule: (id: number, input: ScheduleInput) =>
    request<Schedule>(`/api/schedules/${id}`, { method: "PUT", body: JSON.stringify(input) }),
  deleteSchedule: (id: number) => request<void>(`/api/schedules/${id}`, { method: "DELETE" }),
  recordings: () => request<Recording[]>("/api/recordings"),
  recording: (id: number) => request<Recording>(`/api/recordings/${id}`),
  deleteRecording: (id: number) => request<void>(`/api/recordings/${id}`, { method: "DELETE" }),
  playRecording: (id: number) => request<PlaybackSession>(`/api/recordings/${id}/play`, { method: "POST" }),
  epg: (channelId: number) => request<EpgProgramme[]>(`/api/epg/${channelId}`),
  nowNext: (ids: number[]) => request<Record<string, NowNext>>(`/api/epg/now-next?ids=${ids.join(",")}`),
  liveStatus: () => request<LiveStatus>("/api/live/status"),
  startLive: (channelId: number) => request<StreamSession>(`/api/live/${channelId}`, { method: "POST" }),
  stopLive: (sessionId: string) => request<void>(`/api/live/${sessionId}`, { method: "DELETE" }),
};
