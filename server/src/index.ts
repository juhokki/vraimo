import fs from "node:fs";
import path from "node:path";
import express from "express";
import { config, webDist } from "./config.js";
import { closeDb } from "./db.js";
import { errorHandler, HttpError } from "./http.js";
import { resetHlsDirs, serveHlsFile, stopAllHls } from "./hls.js";
import { initVod, serveVodFile, stopVod } from "./vod.js";
import channelsRouter from "./routes/channels.js";
import epgRouter from "./routes/epg.js";
import favoritesRouter from "./routes/favorites.js";
import liveRouter from "./routes/live.js";
import { touchLiveViewer } from "./live.js";
import recordingsRouter from "./routes/recordings.js";
import schedulesRouter from "./routes/schedules.js";
import { checkFfmpeg, startScheduler, stopScheduler } from "./scheduler.js";
import { warmChannelCache } from "./xtream.js";
import { startEpgGuide, stopEpgGuide } from "./epg.js";
import { startImdb, stopImdb } from "./imdb.js";

const app = express();
app.disable("x-powered-by");
app.use(express.json({ limit: "16kb" }));

app.use("/api", channelsRouter);
app.use("/api/schedules", schedulesRouter);
app.use("/api/recordings", recordingsRouter);
app.use("/api/epg", epgRouter);
app.use("/api/favorites", favoritesRouter);
app.use("/api/live", liveRouter);
app.get("/api/hls/:sessionId/:file", (req, res) => {
  const { sessionId } = req.params;
  touchLiveViewer(sessionId, req.query.viewer);
  // An open live MPEG-TS stream keeps its viewer alive as data flows.
  // A reconnecting MPEG-TS player continues from a point it names (`stream` and `from`, spec CHD-13).
  const { stream, from } = req.query;
  const resume = typeof stream === "string" && typeof from === "string" && /^\d+$/.test(from) ? { id: stream, ms: Number(from) } : undefined;
  serveHlsFile(
    sessionId,
    req.params.file,
    res,
    typeof req.query.viewer === "string" ? req.query.viewer : undefined,
    () => touchLiveViewer(sessionId, req.query.viewer),
    resume,
  );
});
app.get("/api/vod/:id/:file", (req, res) => serveVodFile(req.params.id, req.params.file, res));
app.use("/api", () => {
  throw new HttpError(404, "Not found");
});

if (fs.existsSync(webDist)) {
  app.use(express.static(webDist));
  app.get("/{*splat}", (_req, res) => res.sendFile(path.join(webDist, "index.html")));
} else {
  console.warn(`Frontend build not found at ${webDist} (run "npm run build" or use the Vite dev server)`);
}

app.use(errorHandler);

checkFfmpeg();
resetHlsDirs();
initVod();
warmChannelCache();
startEpgGuide();
startImdb();
await startScheduler();

const server = app.listen(config.port, () => {
  console.log(`Vraimo listening on http://localhost:${config.port}`);
  console.log(`Saving recordings to ${config.saveFolder}`);
});

let closing = false;
async function shutdown(signal: string) {
  if (closing) return;
  closing = true;
  console.log(`${signal} received, shutting down`);
  server.close();
  stopEpgGuide();
  stopImdb();
  await stopAllHls("Server shutting down");
  await stopVod();
  await stopScheduler();
  closeDb();
  process.exit(0);
}

process.on("SIGINT", () => void shutdown("SIGINT"));
process.on("SIGTERM", () => void shutdown("SIGTERM"));
