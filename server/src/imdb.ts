import fs from "node:fs";
import path from "node:path";
import readline from "node:readline";
import { Readable } from "node:stream";
import type { ReadableStream as WebReadableStream } from "node:stream/web";
import { pipeline } from "node:stream/promises";
import { createGunzip } from "node:zlib";
import { config } from "./config.js";
import type { EpgProgramme, ImdbRating } from "./xtream.js";

/**
 * IMDb ratings for guide programmes (spec EPG-05, EPG-06). An index of rated films and series is built from IMDb's
 * non-commercial datasets, saved in dataDir and rebuilt weekly; guide titles are matched against it when served.
 */

const DATASETS = "https://datasets.imdbws.com";
const MIN_VOTES = 1000;
/** Films, checked against the programme's length; and series, whose episodes vary. */
const FILM_TYPES = new Set(["movie", "tvMovie", "tvSpecial", "short", "tvShort"]);
const SERIES_TYPES = new Set(["tvSeries", "tvMiniSeries"]);
const REGIONS = new Set(["FI", "SE"]);
const MAX_AGE_MS = 7 * 24 * 60 * 60_000;
const CHECK_MS = 24 * 60 * 60_000;
const RETRY_MS = 60 * 60_000;
/** The largest file (akas) is about half a GB. */
const DOWNLOAD_TIMEOUT_MS = 30 * 60_000;
const LOOKUP_CACHE_MAX = 20_000;
const INDEX_VERSION = 2;

/** id, rating, votes, start year (0 when unknown), runtime in minutes (0 when unknown or a series), titles (normalized). */
type Entry = [string, number, number, number, number, string[]];

interface IndexFile {
  version: number;
  builtAt: number;
  entries: Entry[];
}

let index: { builtAt: number; byTitle: Map<string, Entry[]> } | null = null;
const lookupCache = new Map<string, Entry | null>();
let checkTimer: NodeJS.Timeout | null = null;
let retryTimer: NodeJS.Timeout | null = null;
let building: AbortController | null = null;

const indexPath = () => path.join(config.dataDir, "imdb-index.json");

/** Compare titles ignoring case, accents, punctuation, "&" against "and", and spacing. */
export function normalizeTitle(title: string): string {
  return title
    .normalize("NFKD")
    .replace(/\p{M}/gu, "")
    .toLowerCase()
    .replace(/&/g, " and ")
    .replace(/[^\p{L}\p{N}]+/gu, " ")
    .trim();
}

/** The guide title without prefixes and markers, and the year it names, if any. */
export function cleanTitle(raw: string): { title: string; year: number | null } {
  let title = raw.trim().replace(/^(elokuva|film|movie)\s*:\s*/i, "");
  let year: number | null = null;
  for (;;) {
    const m = title.match(/\s*\(([^()]*)\)\s*$/);
    if (!m) break;
    const inner = m[1].trim();
    if (/^\d{4}$/.test(inner) && year === null) year = Number(inner);
    else if (!/^(k-?)?\d{1,2}\+?$|^[a-zåäö]{1,3}$/i.test(inner)) break;
    title = title.slice(0, m.index).trim();
  }
  return { title, year };
}

function yearFrom(description: string): number | null {
  const last = new Date().getFullYear() + 1;
  for (const m of description.matchAll(/\b(19[2-9]\d|20\d\d)\b/g)) {
    const y = Number(m[1]);
    if (y <= last) return y;
  }
  return null;
}

function setIndex(builtAt: number, entries: Entry[]): void {
  const byTitle = new Map<string, Entry[]>();
  for (const entry of entries) {
    for (const t of entry[5]) {
      const list = byTitle.get(t);
      if (list) list.push(entry);
      else byTitle.set(t, [entry]);
    }
  }
  index = { builtAt, byTitle };
  lookupCache.clear();
}

/** A film fits a slot from 3/4 of its runtime (cut or sped up) to twice it plus half an hour (adverts). */
const fitsSlot = (runtime: number, minutes: number) => !runtime || (minutes >= runtime * 0.75 && minutes <= runtime * 2 + 30);

function lookup(rawTitle: string, description: string, minutes: number): Entry | null {
  if (!index) return null;
  const { title, year: titleYear } = cleanTitle(rawTitle);
  const year = titleYear ?? yearFrom(description);
  const key = `${title}\u0000${year ?? ""}\u0000${minutes}`;
  const cached = lookupCache.get(key);
  if (cached !== undefined) return cached;

  const candidates = (index.byTitle.get(normalizeTitle(title)) ?? []).filter((e) => fitsSlot(e[4], minutes));
  const near = year === null ? [] : candidates.filter((e) => e[3] && Math.abs(e[3] - year) <= 1);
  const pool = near.length ? near : candidates;
  const best = pool.reduce<Entry | null>((a, e) => (!a || e[2] > a[2] ? e : a), null);

  if (lookupCache.size >= LOOKUP_CACHE_MAX) lookupCache.clear();
  lookupCache.set(key, best);
  return best;
}

/** The programmes with `imdb` added where the title matches; the originals (which may be cached) are not changed. */
export function withRatings(programmes: EpgProgramme[]): EpgProgramme[] {
  if (!index) return programmes;
  return programmes.map((p) => {
    const minutes = Math.round((Date.parse(p.end) - Date.parse(p.start)) / 60_000);
    const e = lookup(p.title, p.description, minutes);
    if (!e) return p;
    const imdb: ImdbRating = { id: e[0], rating: e[1], votes: e[2] };
    return { ...p, imdb };
  });
}

/** Streams a gzipped TSV dataset line by line (header skipped), without saving it. */
async function eachRow(file: string, signal: AbortSignal, onRow: (cols: string[]) => void): Promise<void> {
  const res = await fetch(`${DATASETS}/${file}`, { signal: AbortSignal.any([signal, AbortSignal.timeout(DOWNLOAD_TIMEOUT_MS)]) });
  if (!res.ok || !res.body) throw new Error(`${file}: HTTP ${res.status}`);
  // pipeline() passes a download error (reset, timeout, abort) on to gunzip, so the loop below throws instead of
  // the error going unhandled and crashing the server.
  const gunzip = createGunzip();
  const piped = pipeline(Readable.fromWeb(res.body as WebReadableStream<Uint8Array>), gunzip);
  piped.catch(() => {}); // Seen through gunzip by the loop; awaited below.
  const lines = readline.createInterface({ input: gunzip, crlfDelay: Infinity });
  try {
    let first = true;
    for await (const line of lines) {
      if (first) {
        first = false;
        continue;
      }
      onRow(line.split("\t"));
    }
    await piped;
  } finally {
    gunzip.destroy();
  }
}

async function buildIndex(signal: AbortSignal): Promise<Entry[]> {
  // tconst → entry being built; titles collected in a set first.
  const ratings = new Map<string, { rating: number; votes: number }>();
  await eachRow("title.ratings.tsv.gz", signal, ([id, rating, votes]) => {
    const v = Number(votes);
    if (v >= MIN_VOTES) ratings.set(id, { rating: Number(rating), votes: v });
  });

  const kept = new Map<string, { rating: number; votes: number; year: number; runtime: number; titles: Set<string> }>();
  await eachRow("title.basics.tsv.gz", signal, ([id, type, primary, original, , startYear, , runtime]) => {
    const r = ratings.get(id);
    const film = FILM_TYPES.has(type);
    if (!r || !(film || SERIES_TYPES.has(type))) return;
    const titles = new Set([normalizeTitle(primary), normalizeTitle(original)].filter(Boolean));
    kept.set(id, { ...r, year: Number(startYear) || 0, runtime: film ? Number(runtime) || 0 : 0, titles });
  });
  ratings.clear();

  await eachRow("title.akas.tsv.gz", signal, ([id, , title, region]) => {
    if (!REGIONS.has(region)) return;
    const k = kept.get(id);
    if (!k) return;
    const t = normalizeTitle(title);
    if (t) k.titles.add(t);
  });

  return [...kept].map(([id, k]): Entry => [id, k.rating, k.votes, k.year, k.runtime, [...k.titles]]);
}

async function rebuild(): Promise<void> {
  if (building) return;
  if (retryTimer) clearTimeout(retryTimer);
  retryTimer = null;
  const abort = new AbortController();
  building = abort;
  const started = Date.now();
  console.log("IMDb index build started");
  try {
    const entries = await buildIndex(abort.signal);
    const builtAt = Date.now();
    const file: IndexFile = { version: INDEX_VERSION, builtAt, entries };
    const tmp = `${indexPath()}.tmp`;
    await fs.promises.writeFile(tmp, JSON.stringify(file));
    await fs.promises.rename(tmp, indexPath());
    setIndex(builtAt, entries);
    console.log(`IMDb index built: ${entries.length} titles in ${((Date.now() - started) / 1000).toFixed(1)} s`);
  } catch (err) {
    if (abort.signal.aborted) return;
    console.warn("IMDb index build failed, retrying in 1 h:", err instanceof Error ? err.message : err);
    retryTimer = setTimeout(() => void rebuild(), RETRY_MS);
    retryTimer.unref();
  } finally {
    if (building === abort) building = null;
  }
}

async function loadSaved(): Promise<void> {
  try {
    const file = JSON.parse(await fs.promises.readFile(indexPath(), "utf8")) as IndexFile;
    if (file.version !== INDEX_VERSION || !Array.isArray(file.entries)) return;
    setIndex(file.builtAt, file.entries);
    console.log(`IMDb index loaded: ${file.entries.length} titles`);
  } catch (err) {
    if ((err as NodeJS.ErrnoException).code !== "ENOENT") {
      console.warn("IMDb index could not be read:", err instanceof Error ? err.message : err);
    }
  }
}

function checkAge(): void {
  if (!index || Date.now() - index.builtAt > MAX_AGE_MS) void rebuild();
}

export function startImdb(): void {
  if (!config.imdbRatings) return;
  void loadSaved().then(checkAge);
  checkTimer = setInterval(checkAge, CHECK_MS);
  checkTimer.unref();
}

export function stopImdb(): void {
  if (checkTimer) clearInterval(checkTimer);
  if (retryTimer) clearTimeout(retryTimer);
  checkTimer = retryTimer = null;
  building?.abort();
}
