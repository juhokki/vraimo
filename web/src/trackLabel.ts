import type { AudioTrack, SubtitleTrack } from "./types";

// Broadcasts tag audio with ISO 639-2 codes; Intl.DisplayNames wants the 2-letter form where one exists.
const ISO_639_2_TO_1: Record<string, string> = {
  ara: "ar", bul: "bg", cat: "ca", ces: "cs", cze: "cs", chi: "zh", zho: "zh", dan: "da", deu: "de", ger: "de",
  dut: "nl", nld: "nl", ell: "el", gre: "el", eng: "en", est: "et", fin: "fi", fra: "fr", fre: "fr", heb: "he",
  hin: "hi", hrv: "hr", hun: "hu", ice: "is", isl: "is", ita: "it", jpn: "ja", kor: "ko", lav: "lv", lit: "lt",
  nob: "nb", nno: "nn", nor: "no", pol: "pl", por: "pt", ron: "ro", rum: "ro", rus: "ru", slk: "sk", slo: "sk",
  slv: "sl", spa: "es", srp: "sr", swe: "sv", tha: "th", tur: "tr", ukr: "uk", vie: "vi", sme: "se", smi: "se",
};

// Codes that mean "no real language": undetermined, private use, multiple, original/clean audio.
const NON_LANGUAGES = new Set(["und", "mis", "mul", "zxx", "qaa", "qad", "nar", "orj", "org"]);

let names: Intl.DisplayNames | null = null;
function languageName(code: string): string | null {
  try {
    names ??= new Intl.DisplayNames([navigator.language, "en"], { type: "language" });
    const name = names.of(ISO_639_2_TO_1[code] ?? code);
    if (!name || name.toLowerCase() === code) return null;
    return name.charAt(0).toLocaleUpperCase() + name.slice(1);
  } catch {
    return null;
  }
}

const FLAG_LABELS: Record<string, string> = {
  "visual impaired": "audio description",
  descriptions: "audio description",
  "hearing impaired": "hearing impaired",
  comment: "commentary",
  dub: "dubbed",
  original: "original",
  "clean effects": "clean audio",
};

function layoutHint(channels: string): string | null {
  if (/^5\.1/.test(channels)) return "5.1";
  if (/^7\.1/.test(channels)) return "7.1";
  if (channels === "mono") return "mono";
  return null; // stereo is the norm; don't clutter the label
}

function trackName(language: string | null, index: number): string {
  return (language && !NON_LANGUAGES.has(language) && languageName(language)) || `Track ${index + 1}`;
}

// Two tracks with the same label (e.g. two "Finnish"): number them so they can be told apart.
function disambiguate(labels: string[]): string[] {
  return labels.map((label, i) =>
    labels.filter((l) => l === label).length > 1 ? `${label} (${labels.slice(0, i + 1).filter((l) => l === label).length})` : label,
  );
}

const join = (parts: (string | null | undefined)[]) =>
  parts.filter((x, i, a): x is string => !!x && a.indexOf(x) === i).join(" · ");

/** Human-readable labels for a channel's audio tracks, e.g. "Swedish", "Finnish · audio description", "Track 3". */
export function audioTrackLabels(tracks: AudioTrack[]): string[] {
  return disambiguate(
    tracks.map((t) =>
      join([
        trackName(t.language, t.index),
        t.language === "qad" ? "audio description" : null,
        ...t.flags.map((f) => FLAG_LABELS[f]),
        layoutHint(t.channels),
      ]),
    ),
  );
}

/** Labels for subtitle tracks, e.g. "Finnish", "Finnish · hearing impaired", "Swedish (2)". */
export function subtitleTrackLabels(tracks: SubtitleTrack[]): string[] {
  return disambiguate(tracks.map((t) => join([trackName(t.language, t.index), ...t.flags.map((f) => FLAG_LABELS[f])])));
}
