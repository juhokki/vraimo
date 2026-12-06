import { Readable } from "node:stream";
import { SaxesParser } from "saxes";
import {
  cachedEpgChannelId,
  getEpgChannelIds,
  getProviderEpg,
  normalizeEpgId,
  notEnded,
  parseRetryAfter,
  xmltvUrl,
  type EpgProgramme,
} from "./xtream.js";

/**
 * Guide data comes from the provider's XMLTV file (xmltv.php): every channel in one download, loaded in the
 * background at startup and refreshed periodically. Channels it doesn't cover (no epg_channel_id, or an id missing
 * from the file), and every channel until the first download finishes, use the per-channel API in xtream.ts.
 */

const REFRESH_MS = 6 * 60 * 60_000;
const RETRY_MS = 15 * 60_000;
/** The file is tens of MB; a provider that stalls longer than this is treated as failed. */
const DOWNLOAD_TIMEOUT_MS = 5 * 60_000;

/** XMLTV channel id → programmes (not ended when loaded), sorted by start. Null until the first load succeeds. */
let guide: Map<string, EpgProgramme[]> | null = null;
let refreshTimer: NodeJS.Timeout | null = null;

class XmltvHttpError extends Error {
  constructor(
    public status: number,
    public retryAfterMs: number | null,
  ) {
    super(`XMLTV download failed: HTTP ${status}`);
  }
}

/** "20261207180000 +0200" → ISO time; no offset means UTC. */
function parseXmltvTime(value: string | undefined): number | null {
  const m = value?.trim().match(/^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})?\s*(?:([+-])(\d{2}):?(\d{2}))?/);
  if (!m) return null;
  const [, y, mo, d, h, mi, s, sign, oh, om] = m;
  const utc = Date.UTC(+y, +mo - 1, +d, +h, +mi, +(s ?? 0));
  const offset = sign ? (sign === "-" ? -1 : 1) * (+oh * 60 + +om) * 60_000 : 0;
  const time = utc - offset;
  return Number.isFinite(time) ? time : null;
}

async function downloadGuide(usedIds: Set<string>): Promise<{ guide: Map<string, EpgProgramme[]>; count: number }> {
  const res = await fetch(xmltvUrl(), { signal: AbortSignal.timeout(DOWNLOAD_TIMEOUT_MS) });
  if (!res.ok || !res.body) throw new XmltvHttpError(res.status, parseRetryAfter(res.headers.get("retry-after")));

  const result = new Map<string, EpgProgramme[]>();
  const now = Date.now();
  let count = 0;
  let parseErrors = 0;

  // State for the <programme> being read; null while outside one, or inside one we don't keep.
  let current: { channel: string; start: number; end: number; title: string; description: string } | null = null;
  let field: "title" | "description" | null = null;
  let text = "";

  const parser = new SaxesParser();
  // saxes is strict; a stray entity or similar is skipped instead of losing the whole guide.
  parser.on("error", () => void parseErrors++);
  parser.on("opentag", (tag) => {
    if (tag.name === "programme") {
      const attrs = tag.attributes as Record<string, string>;
      const channel = normalizeEpgId(attrs.channel);
      const start = parseXmltvTime(attrs.start);
      const end = parseXmltvTime(attrs.stop);
      current =
        channel && usedIds.has(channel) && start !== null && end !== null && end > start && end > now
          ? { channel, start, end, title: "", description: "" }
          : null;
    } else if (current && (tag.name === "title" || tag.name === "desc")) {
      field = tag.name === "title" ? "title" : "description";
      text = "";
    }
  });
  parser.on("text", (t) => {
    if (field) text += t;
  });
  parser.on("cdata", (t) => {
    if (field) text += t;
  });
  parser.on("closetag", (tag) => {
    if (field && (tag.name === "title" || tag.name === "desc")) {
      // Several <title lang="…"> may be present: the first non-empty one wins.
      if (current && !current[field]) current[field] = text.trim();
      field = null;
    } else if (tag.name === "programme" && current) {
      const list = result.get(current.channel) ?? [];
      list.push({
        title: current.title || "Untitled",
        description: current.description,
        start: new Date(current.start).toISOString(),
        end: new Date(current.end).toISOString(),
      });
      result.set(current.channel, list);
      count++;
      current = null;
    }
  });

  const body = Readable.fromWeb(res.body as import("node:stream/web").ReadableStream<Uint8Array>);
  body.setEncoding("utf8");
  for await (const chunk of body) parser.write(chunk as string);
  parser.close();

  for (const list of result.values()) list.sort((a, b) => a.start.localeCompare(b.start));
  if (parseErrors > 0) console.warn(`XMLTV guide: skipped ${parseErrors} XML errors`);
  return { guide: result, count };
}

function schedule(delayMs: number): void {
  if (refreshTimer) clearTimeout(refreshTimer);
  refreshTimer = setTimeout(() => void refresh(), delayMs);
  refreshTimer.unref();
}

async function refresh(): Promise<void> {
  const started = Date.now();
  try {
    const usedIds = new Set((await getEpgChannelIds()).values());
    const loaded = await downloadGuide(usedIds);
    const seconds = ((Date.now() - started) / 1000).toFixed(1);
    if (loaded.count === 0) {
      // An empty file would hide guide data the per-channel API may still have.
      console.warn(`XMLTV guide had no programmes for this account's channels (${seconds} s); using per-channel EPG`);
    } else {
      guide = loaded.guide;
      console.log(`XMLTV guide loaded: ${loaded.count} programmes for ${loaded.guide.size} channels in ${seconds} s`);
    }
    schedule(REFRESH_MS);
  } catch (err) {
    const retryMs = err instanceof XmltvHttpError && err.retryAfterMs !== null ? Math.max(err.retryAfterMs, RETRY_MS) : RETRY_MS;
    const reason = err instanceof Error ? err.message : String(err);
    console.warn(`XMLTV guide load failed (${reason}); ${guide ? "keeping the previous guide" : "using per-channel EPG"}, retrying in ${Math.round(retryMs / 60_000)} min`);
    schedule(retryMs);
  }
}

/** Starts loading the XMLTV guide in the background and keeps it refreshed. */
export function startEpgGuide(): void {
  void refresh();
}

export function stopEpgGuide(): void {
  if (refreshTimer) clearTimeout(refreshTimer);
  refreshTimer = null;
}

/**
 * Guide data for a channel (programmes that have not ended): from the XMLTV guide when it covers the channel,
 * otherwise from the per-channel provider API. Throws as getProviderEpg does.
 */
export async function getEpg(channelId: number): Promise<EpgProgramme[]> {
  const epgId = cachedEpgChannelId(channelId);
  const programmes = epgId ? guide?.get(epgId) : undefined;
  if (programmes) return notEnded(programmes);
  return getProviderEpg(channelId);
}
