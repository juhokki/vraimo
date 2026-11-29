import { Router } from "express";
import { z } from "zod";
import { schedules } from "../db.js";
import { HttpError } from "../http.js";
import { cancelSchedule } from "../scheduler.js";
import { getChannel } from "../xtream.js";

const router = Router();

const PAST_LEEWAY_MS = 60_000;

const bodySchema = z.object({
  channelId: z.number().int().positive(),
  title: z.string().trim().max(200).optional(),
  startTime: z.iso.datetime({ offset: true }),
  durationMinutes: z.number().int().min(1).max(1440),
});

const idSchema = z.coerce.number().int().positive();

async function validate(body: unknown, excludeId?: number) {
  const input = bodySchema.parse(body);
  const start = new Date(input.startTime);
  if (start.getTime() < Date.now() - PAST_LEEWAY_MS) {
    throw new HttpError(400, "Start time is in the past");
  }
  const channel = await getChannel(input.channelId).catch(() => {
    throw new HttpError(502, "Failed to fetch data from IPTV source");
  });
  if (!channel) throw new HttpError(400, "Unknown channel");
  const end = new Date(start.getTime() + input.durationMinutes * 60_000);
  const values = {
    channelId: channel.id,
    channelName: channel.name,
    title: input.title || channel.name,
    startTime: start.toISOString(),
    endTime: end.toISOString(),
    durationMinutes: input.durationMinutes,
  };
  const conflict = schedules.findOverlap(values.startTime, values.endTime, excludeId);
  if (conflict) {
    throw new HttpError(409, `Overlaps with "${conflict.title}" (only one recording at a time)`, { conflict });
  }
  return values;
}

function getOr404(rawId: string) {
  const schedule = schedules.get(idSchema.parse(rawId));
  if (!schedule) throw new HttpError(404, "Schedule not found");
  return schedule;
}

router.get("/", (_req, res) => {
  res.json(schedules.list());
});

router.get("/:id", (req, res) => {
  res.json(getOr404(req.params.id));
});

router.post("/", async (req, res) => {
  const values = await validate(req.body);
  res.status(201).json(schedules.create(values));
});

router.put("/:id", async (req, res) => {
  const existing = getOr404(req.params.id);
  if (existing.status !== "scheduled") {
    throw new HttpError(409, `Cannot edit a schedule with status "${existing.status}"`);
  }
  const values = await validate(req.body, existing.id);
  res.json(schedules.update(existing.id, values));
});

router.delete("/:id", async (req, res) => {
  const existing = getOr404(req.params.id);
  if (existing.status === "recording") await cancelSchedule(existing.id);
  schedules.remove(existing.id);
  res.status(204).end();
});

export default router;
