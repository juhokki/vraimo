import crypto from "node:crypto";
import { config } from "./config.js";

/** Identifies the configured provider account (not secret: no password), so per-provider data survives switching. */
export const providerKey = crypto
  .createHash("sha256")
  .update(`${config.xtream.baseUrl.toLowerCase()}\n${config.xtream.username}`)
  .digest("hex")
  .slice(0, 16);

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

interface RawCategory {
  category_id: string | number;
  category_name: string;
}

interface RawStream {
  stream_id: number | string;
  name: string;
  stream_icon?: string | null;
  category_id?: string | number | null;
  epg_channel_id?: string | null;
}

interface Cache {
  fetchedAt: number;
  categories: Category[];
  channels: Channel[];
  /** Stream id → XMLTV channel id (normalized), for streams that have one. Server-side only. */
  epgIds: Map<number, string>;
}

let cache: Cache | null = null;
let inflight: Promise<Cache> | null = null;

async function apiCall<T>(action: string, params: Record<string, string> = {}): Promise<T> {
  const { baseUrl, username, password } = config.xtream;
  const url = new URL(`${baseUrl}/player_api.php`);
  url.searchParams.set("username", username);
  url.searchParams.set("password", password);
  url.searchParams.set("action", action);
  for (const [k, v] of Object.entries(params)) url.searchParams.set(k, v);
  const res = await fetch(url, { signal: AbortSignal.timeout(30_000) });
  if (!res.ok) {
    throw new XtreamHttpError(action, res.status, parseRetryAfter(res.headers.get("retry-after")));
  }
  return (await res.json()) as T;
}

export class XtreamHttpError extends Error {
  constructor(
    action: string,
    public status: number,
    /** From the Retry-After header, if the provider sent one. */
    public retryAfterMs: number | null,
  ) {
    super(`Xtream ${action} failed: HTTP ${status}`);
  }
}

export function parseRetryAfter(value: string | null): number | null {
  if (!value) return null;
  const seconds = Number(value);
  if (Number.isFinite(seconds)) return Math.max(0, seconds * 1000);
  const date = Date.parse(value);
  return Number.isNaN(date) ? null : Math.max(0, date - Date.now());
}

async function fetchAll(): Promise<Cache> {
  const [rawCategories, rawStreams] = await Promise.all([
    apiCall<RawCategory[]>("get_live_categories"),
    apiCall<RawStream[]>("get_live_streams"),
  ]);
  if (!Array.isArray(rawCategories) || !Array.isArray(rawStreams)) {
    throw new Error("Unexpected response from Xtream source (check credentials)");
  }
  const epgIds = new Map<number, string>();
  for (const s of rawStreams) {
    const epgId = normalizeEpgId(s.epg_channel_id);
    if (epgId) epgIds.set(Number(s.stream_id), epgId);
  }
  return {
    fetchedAt: Date.now(),
    epgIds,
    categories: rawCategories.map((c) => ({ id: String(c.category_id), name: c.category_name })),
    channels: rawStreams.map((s) => ({
      id: Number(s.stream_id),
      name: s.name,
      logo: s.stream_icon || null,
      categoryId: s.category_id != null ? String(s.category_id) : null,
    })),
  };
}

/** XMLTV channel ids are matched case-insensitively; providers send "" or "NULL" for streams without one. */
export function normalizeEpgId(value: string | null | undefined): string | null {
  const id = value?.trim().toLowerCase();
  return id && id !== "null" ? id : null;
}

/** A failed background refresh waits this long before the next attempt, so a down provider isn't hit per request. */
const REFRESH_RETRY_MS = 60_000;
let lastFailure = 0;

function startFetch(): Promise<Cache> {
  inflight ??= fetchAll()
    .then((c) => (cache = c))
    .catch((err) => {
      lastFailure = Date.now();
      throw err;
    })
    .finally(() => (inflight = null));
  return inflight;
}

/**
 * Categories and channels, stale-while-revalidate: once anything is cached, callers get it at once. Past the TTL,
 * the copy is still served while a background fetch replaces it (a failed fetch keeps the old copy and is retried
 * a minute later at the earliest). Only the very first load, before anything is cached, waits for the provider.
 */
async function getCache(): Promise<Cache> {
  if (!cache) return startFetch();
  const ttlMs = config.channelCacheTtlMinutes * 60_000;
  const now = Date.now();
  if (now - cache.fetchedAt >= ttlMs && !inflight && now - lastFailure >= REFRESH_RETRY_MS) {
    startFetch().catch((err) => console.error("Background channel list refresh failed:", err));
  }
  return cache;
}

/** Loads the channel list at startup, so the first client doesn't wait for the provider. */
export function warmChannelCache(): void {
  startFetch().catch((err) => console.error("Initial channel list load failed:", err));
}

export async function getCategories(): Promise<Category[]> {
  return (await getCache()).categories;
}

export async function getChannels(): Promise<Channel[]> {
  return (await getCache()).channels;
}

/** Stream id → XMLTV channel id, for streams that have one. */
export async function getEpgChannelIds(): Promise<Map<number, string>> {
  return (await getCache()).epgIds;
}

/** The stream's XMLTV channel id, without waiting: undefined until the channel list has loaded. */
export function cachedEpgChannelId(streamId: number): string | undefined {
  return cache?.epgIds.get(streamId);
}

export async function getChannel(id: number): Promise<Channel | undefined> {
  return (await getCache()).channels.find((c) => c.id === id);
}

// Contains credentials: server-side use only.
export function xmltvUrl(): URL {
  const { baseUrl, username, password } = config.xtream;
  const url = new URL(`${baseUrl}/xmltv.php`);
  url.searchParams.set("username", username);
  url.searchParams.set("password", password);
  return url;
}

// Contains credentials: server-side use only.
export function streamUrl(channelId: number): string {
  const { baseUrl, username, password } = config.xtream;
  return `${baseUrl}/live/${encodeURIComponent(username)}/${encodeURIComponent(password)}/${channelId}.ts`;
}

/** A matched IMDb title (spec EPG-06). */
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
  /** Added when served (imdb.ts), never stored in the guide caches. */
  imdb?: ImdbRating;
}

interface RawEpgListing {
  title?: string;
  description?: string;
  start_timestamp?: string | number;
  stop_timestamp?: string | number;
}

/** Full guide (get_simple_data_table, several days); ended programmes are filtered per response. */
const EPG_FULL_TTL_MS = 24 * 60 * 60_000;
/** Short guide (20 entries), only used when the full guide request fails. */
const EPG_SHORT_TTL_MS = 3 * 60 * 60_000;
/** The full guide answered with no programmes: the channel has no guide data. */
const EPG_EMPTY_TTL_MS = 3 * 60 * 60_000;
/** After a failed fetch, the channel is not asked again for this long (stale data is served meanwhile). */
const EPG_FAILURE_BACKOFF_MS = 5 * 60_000;
/** Pause for all EPG calls after HTTP 429 without a Retry-After header. */
const EPG_RATE_LIMIT_PAUSE_MS = 60_000;

const epgCache = new Map<number, { expiresAt: number; programmes: EpgProgramme[] }>();
const epgFailedUntil = new Map<number, number>();
const epgInflight = new Map<number, Promise<EpgProgramme[]>>();
/** Provider rate limit: no EPG calls before this time. */
let epgPausedUntil = 0;

/** No guide data now: the provider is rate limiting or failed recently, and nothing is cached. */
export class EpgUnavailableError extends Error {
  constructor(public retryAfterMs: number) {
    super("EPG temporarily unavailable from IPTV source");
  }
}

function decodeBase64(value: string | undefined): string {
  if (!value) return "";
  try {
    return Buffer.from(value, "base64").toString("utf8").trim();
  } catch {
    return value;
  }
}

function parseListings(raw: unknown): EpgProgramme[] {
  const listings = (raw as { epg_listings?: RawEpgListing[] } | null)?.epg_listings;
  if (!Array.isArray(listings)) return [];
  return listings
    .map((l) => {
      const start = Number(l.start_timestamp) * 1000;
      const end = Number(l.stop_timestamp) * 1000;
      if (!Number.isFinite(start) || !Number.isFinite(end) || end <= start) return null;
      return {
        title: decodeBase64(l.title) || "Untitled",
        description: decodeBase64(l.description),
        start: new Date(start).toISOString(),
        end: new Date(end).toISOString(),
      };
    })
    .filter((p): p is EpgProgramme => p !== null)
    .sort((a, b) => a.start.localeCompare(b.start));
}

async function fetchEpg(channelId: number): Promise<{ programmes: EpgProgramme[]; ttlMs: number }> {
  const id = String(channelId);
  let full: EpgProgramme[];
  try {
    full = parseListings(await apiCall<unknown>("get_simple_data_table", { stream_id: id }));
  } catch (err) {
    // Rate limited: the short guide would be refused too (loadEpg pauses EPG calls).
    if (err instanceof XtreamHttpError && err.status === 429) throw err;
    // Otherwise the full guide request failed: fall back to the short guide. When the short guide
    // fails as well, the original error decides the backoff.
    try {
      const short = parseListings(await apiCall<unknown>("get_short_epg", { stream_id: id, limit: "20" }));
      return { programmes: short, ttlMs: EPG_SHORT_TTL_MS };
    } catch {
      throw err;
    }
  }
  // An empty full guide means no guide data for this channel; the short guide is empty then too.
  return { programmes: full, ttlMs: full.length > 0 ? EPG_FULL_TTL_MS : EPG_EMPTY_TTL_MS };
}

/** One provider fetch per channel at a time; concurrent callers share it. */
function loadEpg(channelId: number): Promise<EpgProgramme[]> {
  let promise = epgInflight.get(channelId);
  if (promise) return promise;
  promise = fetchEpg(channelId)
    .then(({ programmes, ttlMs }) => {
      epgCache.set(channelId, { expiresAt: Date.now() + ttlMs, programmes });
      epgFailedUntil.delete(channelId);
      return programmes;
    })
    .catch((err: unknown) => {
      const now = Date.now();
      if (err instanceof XtreamHttpError && err.status === 429) {
        const pause = err.retryAfterMs ?? EPG_RATE_LIMIT_PAUSE_MS;
        if (now + pause > epgPausedUntil) {
          epgPausedUntil = now + pause;
          console.warn(`IPTV source rate limited EPG requests (HTTP 429); pausing EPG calls for ${Math.ceil(pause / 1000)} s`);
        }
      }
      if (!(err instanceof EpgUnavailableError)) epgFailedUntil.set(channelId, now + EPG_FAILURE_BACKOFF_MS);
      throw err;
    })
    .finally(() => epgInflight.delete(channelId));
  epgInflight.set(channelId, promise);
  return promise;
}

export function notEnded(programmes: EpgProgramme[]): EpgProgramme[] {
  const nowIso = new Date().toISOString();
  return programmes.filter((p) => p.end > nowIso);
}

/**
 * Guide data for a channel from the per-channel provider API (programmes that have not ended). epg.ts tries the
 * XMLTV guide first and uses this as the fallback. Stale-while-revalidate: past its TTL, cached data is served at
 * once and refetched in the background, so a guide page full of expired channels doesn't wait for the provider.
 * Callers wait only when nothing useful is cached: nothing at all, or only programmes that have all ended. When a
 * refetch fails, or EPG calls are paused or backed off, stale cached data is served. Throws (EpgUnavailableError
 * or the fetch error) only when nothing is cached.
 */
export async function getProviderEpg(channelId: number): Promise<EpgProgramme[]> {
  const now = Date.now();
  const cached = epgCache.get(channelId);
  const stale = cached ? notEnded(cached.programmes) : null;
  if (cached && now < cached.expiresAt) return stale!;

  const blockedUntil = Math.max(epgPausedUntil, epgFailedUntil.get(channelId) ?? 0);
  if (now < blockedUntil) {
    if (stale) return stale;
    throw new EpgUnavailableError(blockedUntil - now);
  }

  // An empty guide from the provider means the channel has none, so it is still the best answer while refetching.
  if (cached && (cached.programmes.length === 0 || stale!.length > 0)) {
    loadEpg(channelId).catch((err: unknown) => {
      if (!(err instanceof EpgUnavailableError)) {
        console.warn(`Background EPG refresh failed for channel ${channelId}:`, err instanceof Error ? err.message : err);
      }
    });
    return stale!;
  }

  try {
    return notEnded(await loadEpg(channelId));
  } catch (err) {
    if (stale) return stale;
    throw err;
  }
}
