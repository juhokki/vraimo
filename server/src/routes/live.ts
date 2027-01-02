import { Router, type Request } from "express";
import { z } from "zod";
import { schedules } from "../db.js";
import { HttpError } from "../http.js";
import { leaveLive, liveChannelId, LiveBusyError, LiveConflictError, liveInfo, startLive } from "../live.js";
import { activeRecording } from "../scheduler.js";
import { getChannel } from "../xtream.js";

const router = Router();

const startSchema = z
  .object({
    takeover: z.boolean().optional(),
    replaces: z.uuid().optional(),
    format: z.enum(["hls", "ts"]).optional(),
  })
  .default({});

// Stable per-browser id sent by the web app; lets the server tell "you" from "someone else".
function clientId(req: Request): string | undefined {
  const parsed = z.uuid().safeParse(req.get("x-client-id"));
  return parsed.success ? parsed.data : undefined;
}

router.get("/status", (req, res) => {
  const rec = activeRecording();
  res.json({
    recordingActive: rec !== null,
    recordingChannelId: rec?.channelId ?? null,
    recordingId: rec?.recordingId ?? null,
    recording: rec,
    liveChannelId: liveChannelId(),
    live: liveInfo(clientId(req)),
    activeSchedules: schedules.countActive(),
  });
});

router.post("/:channelId", async (req, res) => {
  const channelId = z.coerce.number().int().positive().parse(req.params.channelId);
  const options = startSchema.parse(req.body ?? {});
  const channel = await getChannel(channelId);
  if (!channel) throw new HttpError(404, "Unknown channel");
  try {
    res.json(await startLive(channel, { ...options, clientId: clientId(req) }));
  } catch (err) {
    if (err instanceof LiveBusyError) throw new HttpError(409, err.message, { code: "live_busy", ...err.info });
    if (err instanceof LiveConflictError) throw new HttpError(409, err.message, { code: "recording" });
    throw new HttpError(502, err instanceof Error ? err.message : "Failed to start live stream");
  }
});

router.delete("/:sessionId", async (req, res) => {
  const sessionId = z.uuid().parse(req.params.sessionId);
  await leaveLive(sessionId);
  res.status(204).end();
});

export default router;
