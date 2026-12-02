import { Router } from "express";
import { z } from "zod";
import { HttpError } from "../http.js";
import { getEpg, type EpgProgramme } from "../xtream.js";

const router = Router();

const MAX_IDS = 50;
const CONCURRENCY = 4;

const idsSchema = z
  .string()
  .regex(/^\d+(,\d+)*$/)
  .transform((s) => [...new Set(s.split(",").map(Number))])
  .refine((ids) => ids.length <= MAX_IDS, `At most ${MAX_IDS} ids`);

async function safeEpg(channelId: number): Promise<EpgProgramme[]> {
  try {
    return await getEpg(channelId);
  } catch (err) {
    console.warn(`EPG fetch failed for channel ${channelId}:`, err instanceof Error ? err.message : err);
    return [];
  }
}

async function forEachConcurrent(ids: number[], fn: (id: number) => Promise<void>): Promise<void> {
  let index = 0;
  const worker = async () => {
    while (index < ids.length) await fn(ids[index++]);
  };
  await Promise.all(Array.from({ length: CONCURRENCY }, worker));
}

// Full (future) EPG for several channels at once.
router.get("/", async (req, res) => {
  const ids = idsSchema.parse(req.query.ids);
  const result: Record<number, EpgProgramme[]> = {};
  await forEachConcurrent(ids, async (id) => {
    result[id] = await safeEpg(id);
  });
  res.json(result);
});

router.get("/now-next", async (req, res) => {
  const ids = idsSchema.parse(req.query.ids);
  const result: Record<number, { now: EpgProgramme | null; next: EpgProgramme | null }> = {};
  const nowIso = new Date().toISOString();
  await forEachConcurrent(ids, async (id) => {
    const programmes = await safeEpg(id);
    const current = programmes.find((p) => p.start <= nowIso && p.end > nowIso) ?? null;
    const next = programmes.find((p) => p.start >= (current?.end ?? nowIso)) ?? null;
    result[id] = { now: current, next };
  });
  res.json(result);
});

router.get("/:channelId", async (req, res) => {
  const channelId = z.coerce.number().int().positive().parse(req.params.channelId);
  try {
    res.json(await getEpg(channelId));
  } catch (err) {
    console.error("EPG fetch failed:", err);
    throw new HttpError(502, "Failed to fetch EPG from IPTV source");
  }
});

export default router;
