import { Router } from "express";
import { z } from "zod";
import { HttpError } from "../http.js";
import { getCategories, getChannels } from "../xtream.js";

const router = Router();

const querySchema = z.object({
  categoryId: z.string().max(50).optional(),
  search: z.string().max(200).optional(),
  refresh: z.enum(["true", "false"]).optional(),
});

async function fromSource<T>(fn: () => Promise<T>): Promise<T> {
  try {
    return await fn();
  } catch (err) {
    console.error("Xtream source error:", err);
    throw new HttpError(502, "Failed to fetch data from IPTV source");
  }
}

router.get("/categories", async (req, res) => {
  const refresh = req.query.refresh === "true";
  res.json(await fromSource(() => getCategories(refresh)));
});

router.get("/channels", async (req, res) => {
  const q = querySchema.parse(req.query);
  let channels = await fromSource(() => getChannels(q.refresh === "true"));
  if (q.categoryId) channels = channels.filter((c) => c.categoryId === q.categoryId);
  const search = q.search?.trim().toLowerCase();
  if (search) channels = channels.filter((c) => c.name.toLowerCase().includes(search));
  res.json(channels);
});

router.get("/channels/:id", async (req, res) => {
  const id = z.coerce.number().int().positive().parse(req.params.id);
  const channel = (await fromSource(() => getChannels())).find((c) => c.id === id);
  if (!channel) throw new HttpError(404, "Channel not found");
  res.json(channel);
});

export default router;
