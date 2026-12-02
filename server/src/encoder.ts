import { spawn } from "node:child_process";
import { config } from "./config.js";

/**
 * Video encoder for streams that must be re-encoded (subtitles burned in). Copying is used otherwise.
 * NVENC (NVIDIA, incl. older cards like a GTX 1050 Ti) is tried first; it fails fast without a usable GPU/driver.
 */
export type VideoEncoder = "h264_nvenc" | "libx264";

const KEYFRAME_SECONDS = 2;

let detected: Promise<VideoEncoder> | null = null;

function canEncode(encoder: string): Promise<boolean> {
  return new Promise((resolve) => {
    const child = spawn(
      config.ffmpegPath,
      ["-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", "color=c=black:s=256x144:d=0.2", "-frames:v", "3", "-c:v", encoder, "-f", "null", "-"],
      { stdio: "ignore", windowsHide: true },
    );
    const timer = setTimeout(() => child.kill(), 15_000);
    child.on("error", () => resolve(false));
    child.on("close", (code) => {
      clearTimeout(timer);
      resolve(code === 0);
    });
  });
}

/** Detected once, on first use; later calls reuse the answer. */
export function videoEncoder(): Promise<VideoEncoder> {
  detected ??= canEncode("h264_nvenc").then((ok) => {
    const encoder: VideoEncoder = ok ? "h264_nvenc" : "libx264";
    console.log(`[encoder] subtitle burn-in will use ${encoder}${ok ? " (GPU)" : " (CPU; no usable NVENC)"}`);
    return encoder;
  });
  return detected;
}

/** Output video options for a re-encoded live stream, with keyframes aligned to HLS segment boundaries. */
function encoderArgs(encoder: VideoEncoder): string[] {
  const keyframes = ["-force_key_frames", `expr:gte(t,n_forced*${KEYFRAME_SECONDS})`];
  if (encoder === "h264_nvenc") {
    // Forced keyframes must be IDR frames, or the HLS muxer never gets a point to cut a new segment.
    return ["-c:v", "h264_nvenc", "-preset", "p4", "-tune", "ll", "-rc", "vbr", "-cq", "21", "-b:v", "0",
      "-maxrate", "12M", "-bufsize", "24M", ...keyframes, "-forced-idr", "1"];
  }
  return ["-c:v", "libx264", "-preset", "veryfast", "-tune", "zerolatency", "-crf", "21", "-maxrate", "12M", "-bufsize", "24M", ...keyframes];
}

/**
 * Video options that draw subtitle stream `0:s:<subtitleIndex>` onto the picture and re-encode it.
 * DVB subtitles often use a smaller canvas than the video (e.g. 1280x720 on 1080p), so the subtitle
 * layer is scaled to the video's size first (`scale` with a reference input; the video is split for it).
 * Between subtitles ffmpeg feeds empty frames, so the picture never waits for the next subtitle.
 */
export function burnInVideoArgs(subtitleIndex: number, encoder: VideoEncoder): string[] {
  const graph =
    `[0:v:0]split[vid][ref];` +
    `[0:s:${subtitleIndex}][ref]scale=w=rw:h=rh[sub];` +
    `[vid][sub]overlay=eof_action=pass:repeatlast=0,format=yuv420p[v]`;
  return ["-filter_complex", graph, "-map", "[v]", ...encoderArgs(encoder)];
}
