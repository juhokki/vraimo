import path from "node:path";
import { spawn } from "node:child_process";
import { config } from "./config.js";
import type { AudioTrack, SubtitleTrack } from "./tracks.js";

/**
 * HLS with one audio rendition per audio track (spec CHD-15, PLY-09). The video and every subtitle stream go to
 * the main playlist (index.m3u8) as copied MPEG-TS; each audio track becomes its own audio-only playlist
 * (audio<N>.m3u8 for input track N, AAC). A master playlist lists them, so every player picks its own audio, and
 * players that can draw DVB subtitles (ExoPlayer) pick their own subtitles from the main segments.
 *
 * ffmpeg's hls muxer only takes WebVTT subtitles, so the generic segment muxer writes each playlist. All outputs
 * come from one ffmpeg and share its timestamps, so players keep them in sync although their segments are cut
 * independently.
 */

export const MAIN_PLAYLIST = "index.m3u8";
export const MASTER_PLAYLIST = "master.m3u8";
export const audioPlaylist = (index: number) => `audio${index}.m3u8`;
/** Files a rendition directory may serve (besides the master, which is built per request or written once). */
export const RENDITION_FILE_PATTERN = /^(index\.m3u8|seg_\d{5}\.ts|audio\d+\.m3u8|audio\d+_\d{5}\.ts)$/;

export interface RenditionLayout {
  /** Input audio tracks (0:a:N), one rendition each; may be empty (no audio). */
  audio: Pick<AudioTrack, "index" | "language">[];
  /** The rendition players start with (input track index). */
  defaultAudio: number;
  /** RFC 6381 codecs for the master's STREAM-INF (e.g. "avc1.640028,mp4a.40.2"), or null to let players probe. */
  codecs: string | null;
}

/** How the playlists grow: a sliding live window, or every segment (a recording, ENDLIST when done). */
export type PlaylistMode = "live" | "all";

const segmentArgs = (dir: string, playlist: string, segments: string, mode: PlaylistMode) => [
  "-f", "segment",
  "-segment_format", "mpegts",
  // Live segments are short because players can start only once the first one is complete, and the stream
  // arrives in real time. Copied video is cut at the next keyframe, so a segment is never shorter than a GOP.
  "-segment_time", mode === "live" ? "2" : "6",
  "-segment_list_type", "hls",
  "-segment_list", path.join(dir, playlist),
  // Live: the last 12 segments (about 24 s), and file names wrap after 200 (the segment muxer never deletes), so a
  // name is only reused long after players have stopped asking for it. Otherwise every segment is listed and kept.
  ...(mode === "live" ? ["-segment_list_size", "12", "-segment_list_flags", "+live", "-segment_wrap", "200"] : ["-segment_list_size", "0"]),
  path.join(dir, segments),
];

/** ffmpeg output options writing a rendition layout into `dir`. */
export function renditionOutputArgs(dir: string, audioIndexes: number[], mode: PlaylistMode): string[] {
  return [
    "-map", "0:v:0?", "-c:v", "copy",
    "-map", "0:s?", "-c:s", "copy",
    ...segmentArgs(dir, MAIN_PLAYLIST, "seg_%05d.ts", mode),
    ...audioIndexes.flatMap((i) => [
      "-map", `0:a:${i}`, "-c:a", "aac", "-ac", "2", "-b:a", "160k",
      ...segmentArgs(dir, audioPlaylist(i), `audio${i}_%05d.ts`, mode),
    ]),
  ];
}

/**
 * ffmpeg output options for live TV's MPEG-TS stream on stdout (shared by TsFanout): the same tracks as the
 * renditions, in one stream that a player starts at its first keyframe instead of a whole segment. Packets are
 * flushed as written, so they reach players without waiting for ffmpeg's output buffer to fill.
 */
export function liveTsOutputArgs(audioIndexes: number[]): string[] {
  return [
    "-map", "0:v:0?", "-c:v", "copy",
    ...audioIndexes.flatMap((i) => ["-map", `0:a:${i}`]),
    "-map", "0:s?", "-c:s", "copy",
    ...(audioIndexes.length > 0 ? ["-c:a", "aac", "-ac", "2", "-b:a", "160k"] : []),
    "-f", "mpegts", "-flush_packets", "1", "pipe:1",
  ];
}

/** Every playlist a layout writes; players get the master only once all of them exist. */
export const layoutPlaylists = (layout: RenditionLayout) => [MAIN_PLAYLIST, ...layout.audio.map((a) => audioPlaylist(a.index))];

/**
 * The master playlist. `query` (e.g. "?viewer=…") is added to every playlist URI: live players' reloads of the
 * media playlists keep their viewer alive that way, since they don't reload the master.
 */
export function masterPlaylist(layout: RenditionLayout, query = ""): string {
  const quote = (s: string) => s.replace(/"/g, "'");
  const hasAudio = layout.audio.length > 0;
  const codecs = layout.codecs ? `,CODECS="${layout.codecs}"` : "";
  return [
    "#EXTM3U",
    "#EXT-X-VERSION:3",
    ...layout.audio.map(
      (a, i) =>
        // NAME only has to be unique within the group; players show their own track names (spec CHD-16).
        `#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Track ${i + 1}${a.language ? ` (${quote(a.language)})` : ""}"` +
        (a.language ? `,LANGUAGE="${quote(a.language)}"` : "") +
        `,DEFAULT=${a.index === layout.defaultAudio ? "YES" : "NO"},AUTOSELECT=YES,URI="${audioPlaylist(a.index)}${query}"`,
    ),
    `#EXT-X-STREAM-INF:BANDWIDTH=8000000${codecs}${hasAudio ? ',AUDIO="aud"' : ""}`,
    `${MAIN_PLAYLIST}${query}`,
    "",
  ].join("\n");
}

const AVC_PROFILES: Record<string, string> = {
  "constrained baseline": "42E0",
  baseline: "4200",
  main: "4D40",
  extended: "5800",
  high: "6400",
  "high 10": "6E00",
  "high 4:2:2": "7A00",
  "high 4:4:4 predictive": "F400",
};

/**
 * RFC 6381 codecs for the video as copied plus AAC-LC audio (always what the renditions carry), or null when the
 * video codec has no string we can build (players then probe the segments). Without a known level, 4.0 is used:
 * players only use it to set up their decoders, and broadcast H.264 is High@4.0 or close.
 */
export function streamCodecs(video: { codec: string; profile?: string | null; level?: number | null } | null, hasAudio: boolean): string | null {
  let v: string | null = null;
  if (video?.codec === "h264") {
    const profile = AVC_PROFILES[(video.profile ?? "high").toLowerCase()] ?? "6400";
    const level = video.level && video.level > 0 ? video.level : 40;
    v = `avc1.${profile}${level.toString(16).padStart(2, "0").toUpperCase()}`;
  } else if (video?.codec === "hevc") {
    v = "hvc1.1.6.L120.90";
  }
  if (!v) return null;
  return hasAudio ? `${v},mp4a.40.2` : v;
}

const ffprobePath =
  config.ffprobePath ??
  (path.dirname(config.ffmpegPath) === "."
    ? "ffprobe"
    : path.join(path.dirname(config.ffmpegPath), path.basename(config.ffmpegPath).replace(/ffmpeg/i, "ffprobe")));

export interface ProbedMedia {
  video: { codec: string; profile: string | null; level: number | null } | null;
  audio: AudioTrack[];
  subtitles: SubtitleTrack[];
}

interface FfprobeStream {
  codec_type?: string;
  codec_name?: string;
  profile?: string;
  level?: number;
  channel_layout?: string;
  tags?: { language?: string };
  disposition?: Record<string, number>;
}

const DISPOSITIONS: Record<string, string> = {
  default: "default", dub: "dub", original: "original", comment: "comment", visual_impaired: "visual impaired",
  hearing_impaired: "hearing impaired", clean_effects: "clean effects", forced: "forced", descriptions: "descriptions",
};

/** A recording file's streams (ffprobe), numbered like ffmpeg's 0:a:N / 0:s:N. */
export function probeMedia(file: string): Promise<ProbedMedia> {
  return new Promise((resolve, reject) => {
    const child = spawn(ffprobePath, ["-v", "error", "-show_streams", "-of", "json", file], { stdio: ["ignore", "pipe", "pipe"], windowsHide: true });
    let out = "";
    let err = "";
    child.stdout.on("data", (c: Buffer) => (out += c.toString()));
    child.stderr.on("data", (c: Buffer) => (err = (err + c.toString()).slice(-500)));
    child.on("error", reject);
    child.on("close", (code) => {
      if (code !== 0) return reject(new Error(err.trim() || `ffprobe exited with code ${code}`));
      const streams = (JSON.parse(out) as { streams?: FfprobeStream[] }).streams ?? [];
      const lang = (s: FfprobeStream) => (s.tags?.language && /^[a-z]{2,3}$/i.test(s.tags.language) ? s.tags.language.toLowerCase() : null);
      const flags = (s: FfprobeStream) => Object.entries(s.disposition ?? {}).filter(([k, v]) => v && DISPOSITIONS[k]).map(([k]) => DISPOSITIONS[k]);
      const v = streams.find((s) => s.codec_type === "video");
      resolve({
        video: v?.codec_name ? { codec: v.codec_name, profile: v.profile ?? null, level: v.level ?? null } : null,
        audio: streams.filter((s) => s.codec_type === "audio").map((s, index) => ({
          index, language: lang(s), codec: s.codec_name ?? "", channels: s.channel_layout ?? "", flags: flags(s),
        })),
        subtitles: streams.filter((s) => s.codec_type === "subtitle").map((s, index) => ({
          index, language: lang(s), codec: s.codec_name ?? "", flags: flags(s),
        })),
      });
    });
  });
}

/** The layout for a probed file: every audio track, the first as default. */
export const fileLayout = (media: ProbedMedia): RenditionLayout => ({
  audio: media.audio,
  defaultAudio: media.audio[0]?.index ?? 0,
  codecs: streamCodecs(media.video, media.audio.length > 0),
});
