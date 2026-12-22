import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { z } from "zod";

const rootDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..", "..");

const configSchema = z.object({
  xtream: z.object({
    baseUrl: z.url().transform((u) => u.replace(/\/+$/, "")),
    username: z.string().min(1),
    password: z.string().min(1),
  }),
  saveFolder: z.string().min(1),
  port: z.number().int().min(1).max(65535).default(8080),
  ffmpegPath: z.string().min(1).default("ffmpeg"),
  ffprobePath: z.string().min(1).optional(),
  dataDir: z.string().min(1).default("./data"),
  channelCacheTtlMinutes: z.number().positive().default(360),
  /** IMDb ratings for guide programmes, from IMDb's datasets (spec EPG-05). */
  imdbRatings: z.boolean().default(true),
});

export type Config = z.infer<typeof configSchema>;

function loadConfig(): Config {
  const configPath = path.resolve(process.env.CONFIG_PATH ?? path.join(rootDir, "config.json"));
  if (!fs.existsSync(configPath)) {
    throw new Error(`Config file not found: ${configPath} (copy config.template.json to config.json)`);
  }
  const raw: unknown = JSON.parse(fs.readFileSync(configPath, "utf8"));
  const result = configSchema.safeParse(raw);
  if (!result.success) {
    throw new Error(`Invalid config in ${configPath}:\n${z.prettifyError(result.error)}`);
  }
  const baseDir = path.dirname(configPath);
  const cfg = result.data;
  cfg.saveFolder = path.resolve(baseDir, cfg.saveFolder);
  cfg.dataDir = path.resolve(baseDir, cfg.dataDir);
  fs.mkdirSync(cfg.saveFolder, { recursive: true });
  fs.mkdirSync(cfg.dataDir, { recursive: true });
  return cfg;
}

export const config = loadConfig();
export const webDist = path.join(rootDir, "web", "dist");
