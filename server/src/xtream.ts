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
}

interface Cache {
  fetchedAt: number;
  categories: Category[];
  channels: Channel[];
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
  if (!res.ok) throw new Error(`Xtream ${action} failed: HTTP ${res.status}`);
  return (await res.json()) as T;
}

async function fetchAll(): Promise<Cache> {
  const [rawCategories, rawStreams] = await Promise.all([
    apiCall<RawCategory[]>("get_live_categories"),
    apiCall<RawStream[]>("get_live_streams"),
  ]);
  if (!Array.isArray(rawCategories) || !Array.isArray(rawStreams)) {
    throw new Error("Unexpected response from Xtream source (check credentials)");
  }
  return {
    fetchedAt: Date.now(),
    categories: rawCategories.map((c) => ({ id: String(c.category_id), name: c.category_name })),
    channels: rawStreams.map((s) => ({
      id: Number(s.stream_id),
      name: s.name,
      logo: s.stream_icon || null,
      categoryId: s.category_id != null ? String(s.category_id) : null,
    })),
  };
}

async function getCache(refresh = false): Promise<Cache> {
  const ttlMs = config.channelCacheTtlMinutes * 60_000;
  if (!refresh && cache && Date.now() - cache.fetchedAt < ttlMs) return cache;
  inflight ??= fetchAll()
    .then((c) => (cache = c))
    .finally(() => (inflight = null));
  try {
    return await inflight;
  } catch (err) {
    if (cache) return cache;
    throw err;
  }
}

export async function getCategories(refresh = false): Promise<Category[]> {
  return (await getCache(refresh)).categories;
}

export async function getChannels(refresh = false): Promise<Channel[]> {
  return (await getCache(refresh)).channels;
}

export async function getChannel(id: number): Promise<Channel | undefined> {
  return (await getCache()).channels.find((c) => c.id === id);
}

// Contains credentials: server-side use only.
export function streamUrl(channelId: number): string {
  const { baseUrl, username, password } = config.xtream;
  return `${baseUrl}/live/${encodeURIComponent(username)}/${encodeURIComponent(password)}/${channelId}.ts`;
}

export interface EpgProgramme {
  title: string;
  description: string;
  start: string;
  end: string;
}

interface RawEpgListing {
  title?: string;
  description?: string;
  start_timestamp?: string | number;
  stop_timestamp?: string | number;
}

const EPG_TTL_MS = 15 * 60_000;
const epgCache = new Map<number, { fetchedAt: number; programmes: EpgProgramme[] }>();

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

export async function getEpg(channelId: number): Promise<EpgProgramme[]> {
  const cached = epgCache.get(channelId);
  let programmes: EpgProgramme[];
  if (cached && Date.now() - cached.fetchedAt < EPG_TTL_MS) {
    programmes = cached.programmes;
  } else {
    const id = String(channelId);
    programmes = parseListings(await apiCall<unknown>("get_simple_data_table", { stream_id: id }));
    if (programmes.length === 0) {
      programmes = parseListings(await apiCall<unknown>("get_short_epg", { stream_id: id, limit: "20" }));
    }
    epgCache.set(channelId, { fetchedAt: Date.now(), programmes });
  }
  const nowIso = new Date().toISOString();
  return programmes.filter((p) => p.end > nowIso);
}
