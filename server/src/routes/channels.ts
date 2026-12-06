import { Router } from "express";
import { z } from "zod";
import { audioChosen, PLAYER_SUBTITLE_CODECS, resolveAudioIndex, resolveSubtitleIndex, subtitlesChosen } from "../tracks.js";
import { channelAudio, channelSubtitles } from "../db.js";
import { HttpError } from "../http.js";
import { getCategories, getChannels } from "../xtream.js";

const router = Router();

const querySchema = z.object({
  categoryId: z.string().max(50).optional(),
  search: z.string().max(200).optional(),
});

async function fromSource<T>(fn: () => Promise<T>): Promise<T> {
  try {
    return await fn();
  } catch (err) {
    console.error("Xtream source error:", err);
    throw new HttpError(502, "Failed to fetch data from IPTV source");
  }
}

router.get("/categories", async (_req, res) => {
  res.json(await fromSource(() => getCategories()));
});

router.get("/channels", async (req, res) => {
  const q = querySchema.parse(req.query);
  let channels = await fromSource(() => getChannels());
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

// Saved per channel: the audio every device starts with. Live TV carries every audio track and each player picks
// its own, so changing it never restarts the stream; recordings keep every track.
router.put("/channels/:id/audio", async (req, res) => {
  const id = z.coerce.number().int().positive().parse(req.params.id);
  const { index } = z.object({ index: z.number().int().min(0) }).parse(req.body);
  const track = channelAudio.get(id)?.tracks?.find((t) => t.index === index);
  if (!track) throw new HttpError(400, "Unknown audio track for this channel");
  channelAudio.select(id, index, track.language);
  res.status(204).end();
});

// Only the formats players draw themselves are offered (DVB subtitles); the stream carries all of them.
const playable = (id: number) => channelSubtitles.get(id)?.tracks?.filter((t) => PLAYER_SUBTITLE_CODECS.has(t.codec)) ?? null;

router.get("/channels/:id/subtitles", (req, res) => {
  const id = z.coerce.number().int().positive().parse(req.params.id);
  res.json({ tracks: playable(id), selected: resolveSubtitleIndex(id), chosen: subtitlesChosen(id) });
});

// Saved per channel, so every device starts with it. The live stream carries every subtitle track and each
// player shows the one chosen on its device, so changing it never restarts the stream for others.
router.put("/channels/:id/subtitles", async (req, res) => {
  const id = z.coerce.number().int().positive().parse(req.params.id);
  const { index } = z.object({ index: z.number().int().min(0).nullable() }).parse(req.body);
  if (index === null) {
    channelSubtitles.select(id, null, null);
  } else {
    const track = playable(id)?.find((t) => t.index === index);
    if (!track) throw new HttpError(400, "Unknown subtitle track for this channel");
    channelSubtitles.select(id, index, track.language);
  }
  res.status(204).end();
});

// Saves audio and subtitle preferences together (settings dialog, first-time prompt). Nothing restarts: players
// switch by themselves.
router.put("/channels/:id/tracks", async (req, res) => {
  const id = z.coerce.number().int().positive().parse(req.params.id);
  const body = z
    .object({ audio: z.number().int().min(0).optional(), subtitles: z.number().int().min(0).nullable().optional() })
    .parse(req.body);
  const audioTrack = body.audio === undefined ? undefined : channelAudio.get(id)?.tracks?.find((t) => t.index === body.audio);
  if (body.audio !== undefined && !audioTrack) throw new HttpError(400, "Unknown audio track for this channel");
  const subtitleTrack = typeof body.subtitles === "number" ? playable(id)?.find((t) => t.index === body.subtitles) : undefined;
  if (typeof body.subtitles === "number" && !subtitleTrack) throw new HttpError(400, "Unknown subtitle track for this channel");

  if (audioTrack) channelAudio.select(id, audioTrack.index, audioTrack.language);
  if (body.subtitles !== undefined) channelSubtitles.select(id, subtitleTrack?.index ?? null, subtitleTrack?.language ?? null);
  res.status(204).end();
});

export default router;
