import { Router } from "express";
import { z } from "zod";
import { HttpError } from "../http.js";
import { liveChannelId, LiveConflictError, startLive, stopLive } from "../live.js";
import { activeRecording } from "../scheduler.js";
import { getChannel } from "../xtream.js";

const router = Router();

router.get("/status", (_req, res) => {
  const rec = activeRecording();
  res.json({
    recordingActive: rec !== null,
    recordingChannelId: rec?.channelId ?? null,
    recordingId: rec?.recordingId ?? null,
    recording: rec,
    liveChannelId: liveChannelId(),
  });
});

router.post("/:channelId", async (req, res) => {
  const channelId = z.coerce.number().int().positive().parse(req.params.channelId);
  if (!(await getChannel(channelId))) throw new HttpError(404, "Unknown channel");
  try {
    res.json(await startLive(channelId));
  } catch (err) {
    if (err instanceof LiveConflictError) throw new HttpError(409, err.message);
    throw new HttpError(502, err instanceof Error ? err.message : "Failed to start live stream");
  }
});

router.delete("/:sessionId", async (req, res) => {
  const sessionId = z.uuid().parse(req.params.sessionId);
  await stopLive("Stopped by viewer", sessionId);
  res.status(204).end();
});

export default router;
