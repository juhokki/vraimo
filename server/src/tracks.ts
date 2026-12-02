import { channelAudio, channelSubtitles } from "./db.js";

export interface AudioTrack {
  /** Position among the input's audio streams, as used by `-map 0:a:<index>`. */
  index: number;
  /** ISO 639-2 code from the stream (e.g. "fin"), or null when the broadcaster gives none. */
  language: string | null;
  codec: string;
  /** Channel layout as ffmpeg prints it, e.g. "stereo" or "5.1(side)". */
  channels: string;
  /** Dispositions such as "default" or "visual impaired". */
  flags: string[];
}

export interface SubtitleTrack {
  /** Position among the input's subtitle streams, as used by `0:s:<index>`. */
  index: number;
  language: string | null;
  codec: string;
  /** Dispositions such as "hearing impaired". */
  flags: string[];
}

/** Bitmap subtitle formats ffmpeg can decode and draw onto the video (teletext needs libzvbi, which our ffmpeg lacks). */
export const BURNABLE_SUBTITLE_CODECS = new Set(["dvb_subtitle", "hdmv_pgs_subtitle", "dvd_subtitle"]);

export interface ParsedTracks {
  audio: AudioTrack[];
  subtitles: SubtitleTrack[];
}

// e.g. "  Stream #0:2[0x102](swe): Audio: aac (LC) ([15][0][0][0] / 0x000F), 48000 Hz, stereo, fltp, 128 kb/s (visual impaired)"
const STREAM_LINE = /^\s*Stream #0:\d+(?:\[0x[0-9a-f]+\])?(?:\(([^)]+)\))?: (Audio|Subtitle): ([^\s,(]+)(.*)$/i;
const AUDIO_DETAILS = /^[^,]*(?:, \d+ Hz)?(?:, ([^,]+))?/;
const DISPOSITION = /\((default|dub|original|comment|lyrics|karaoke|forced|hearing impaired|visual impaired|clean effects|descriptions|dependent)\)/gi;

const language = (lang: string | undefined) => (lang && /^[a-z]{2,3}$/i.test(lang) ? lang.toLowerCase() : null);
const dispositions = (rest: string) => [...rest.matchAll(DISPOSITION)].map((d) => d[1].toLowerCase());

/**
 * Collects the input's audio and subtitle streams from ffmpeg's `-loglevel info` startup output, fed in chunks.
 * Returns them once the input section is complete (at "Stream mapping:" / "Output #0"), otherwise null.
 */
export function createTrackParser(): (chunk: string) => ParsedTracks | null {
  let buffer = "";
  const found: ParsedTracks = { audio: [], subtitles: [] };
  let done = false;
  return (chunk) => {
    if (done) return null;
    buffer += chunk;
    const lines = buffer.split(/\r?\n/);
    buffer = lines.pop() ?? "";
    for (const line of lines) {
      if (/^\s*(Stream mapping:|Output #0)/.test(line)) {
        done = true;
        return found;
      }
      const m = STREAM_LINE.exec(line);
      if (!m) continue;
      const [, lang, kind, codec, rest] = m;
      if (kind.toLowerCase() === "audio") {
        const channels = AUDIO_DETAILS.exec(rest)?.[1] ?? "";
        found.audio.push({ index: found.audio.length, language: language(lang), codec, channels: channels.trim(), flags: dispositions(rest) });
      } else {
        found.subtitles.push({ index: found.subtitles.length, language: language(lang), codec, flags: dispositions(rest) });
      }
    }
    // Keep the buffer bounded if ffmpeg never prints the input section (e.g. it failed to open).
    if (buffer.length > 10_000) buffer = buffer.slice(-2_000);
    return null;
  };
}

/** Saved choice resolved against the tracks seen on the channel: language first (stable if the order changes), then position. */
function resolve(
  tracks: { index: number; language: string | null }[],
  selectedIndex: number | null,
  selectedLanguage: string | null,
): number | null {
  if (selectedIndex === null) return null;
  if (selectedLanguage) {
    const sameLanguage = tracks.filter((t) => t.language === selectedLanguage);
    // Prefer the exact saved position if several tracks share the language (e.g. regular + hearing impaired).
    const exact = sameLanguage.find((t) => t.index === selectedIndex);
    if (exact) return exact.index;
    if (sameLanguage.length) return sameLanguage[0].index;
  }
  return tracks.some((t) => t.index === selectedIndex) ? selectedIndex : null;
}

/** The audio stream to play/record for a channel (0 until its tracks are known or nothing was chosen). */
export function resolveAudioIndex(channelId: number): number {
  const saved = channelAudio.get(channelId);
  if (!saved?.tracks?.length) return 0;
  return resolve(saved.tracks, saved.selectedIndex, saved.selectedLanguage) ?? 0;
}

/** The subtitle stream to burn into the channel's live video, or null for none. */
export function resolveSubtitleIndex(channelId: number): number | null {
  const saved = channelSubtitles.get(channelId);
  if (!saved?.tracks?.length) return null;
  const index = resolve(saved.tracks, saved.selectedIndex, saved.selectedLanguage);
  const track = index === null ? undefined : saved.tracks.find((t) => t.index === index);
  return track && BURNABLE_SUBTITLE_CODECS.has(track.codec) ? track.index : null;
}

/** True once the channel's audio layout has been seen (needed before recording a single chosen track). */
export function knownAudioTracks(channelId: number): AudioTrack[] | null {
  return channelAudio.get(channelId)?.tracks ?? null;
}
