import { Router } from "express";
import { z } from "zod";
import { audioChosen, BURNABLE_SUBTITLE_CODECS, resolveAudioIndex, resolveSubtitleIndex, subtitlesChosen } from "../tracks.js";
import { channelAudio, channelSubtitles } from "../db.js";
import { HttpError } from "../http.js";
import { AUDIO_CHANGED, restartLiveMedia, SUBTITLES_CHANGED } from "../live.js";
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

// Audio tracks are learned when the channel is first watched; until then tracks is null.
router.get("/channels/:id/audio", (req, res) => {
  const id = z.coerce.number().int().positive().parse(req.params.id);
  const saved = channelAudio.get(id);
  res.json({ tracks: saved?.tracks ?? null, selected: resolveAudioIndex(id), chosen: audioChosen(id) });
});

// The selection is per channel and shared: it applies to live TV (restarted for everyone) and to new recordings.
router.put("/channels/:id/audio", async (req, res) => {
  const id = z.coerce.number().int().positive().parse(req.params.id);
  const { index } = z.object({ index: z.number().int().min(0) }).parse(req.body);
  const track = channelAudio.get(id)?.tracks?.find((t) => t.index === index);
  if (!track) throw new HttpError(400, "Unknown audio track for this channel");
  channelAudio.select(id, index, track.language);
  await restartLiveMedia(id, AUDIO_CHANGED);
  res.status(204).end();
});

// Only bitmap formats that can be drawn onto the video are offered (teletext needs an ffmpeg with libzvbi).
const burnable = (id: number) => channelSubtitles.get(id)?.tracks?.filter((t) => BURNABLE_SUBTITLE_CODECS.has(t.codec)) ?? null;

router.get("/channels/:id/subtitles", (req, res) => {
  const id = z.coerce.number().int().positive().parse(req.params.id);
  res.json({ tracks: burnable(id), selected: resolveSubtitleIndex(id), chosen: subtitlesChosen(id) });
});

// Like audio, per channel and shared: subtitles are burned into the live picture for everyone watching.
router.put("/channels/:id/subtitles", async (req, res) => {
  const id = z.coerce.number().int().positive().parse(req.params.id);
  const { index } = z.object({ index: z.number().int().min(0).nullable() }).parse(req.body);
  if (index === null) {
    channelSubtitles.select(id, null, null);
  } else {
    const track = burnable(id)?.find((t) => t.index === index);
    if (!track) throw new HttpError(400, "Unknown subtitle track for this channel");
    channelSubtitles.select(id, index, track.language);
  }
  await restartLiveMedia(id, SUBTITLES_CHANGED);
  res.status(204).end();
});

// Saves audio and subtitle preferences together (first-time prompt), restarting the live stream only once.
router.put("/channels/:id/tracks", async (req, res) => {
  const id = z.coerce.number().int().positive().parse(req.params.id);
  const body = z
    .object({ audio: z.number().int().min(0).optional(), subtitles: z.number().int().min(0).nullable().optional() })
    .parse(req.body);
  const audioTrack = body.audio === undefined ? undefined : channelAudio.get(id)?.tracks?.find((t) => t.index === body.audio);
  if (body.audio !== undefined && !audioTrack) throw new HttpError(400, "Unknown audio track for this channel");
  const subtitleTrack = typeof body.subtitles === "number" ? burnable(id)?.find((t) => t.index === body.subtitles) : undefined;
  if (typeof body.subtitles === "number" && !subtitleTrack) throw new HttpError(400, "Unknown subtitle track for this channel");

  if (audioTrack) channelAudio.select(id, audioTrack.index, audioTrack.language);
  if (body.subtitles !== undefined) channelSubtitles.select(id, subtitleTrack?.index ?? null, subtitleTrack?.language ?? null);
  await restartLiveMedia(id, body.subtitles !== undefined ? SUBTITLES_CHANGED : AUDIO_CHANGED);
  res.status(204).end();
});

export default router;
