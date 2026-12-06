/**
 * An audio track as the server lists it: its language (ISO 639-2, e.g. "fin") and its position among the tracks of
 * that language. The player finds it among the stream's audio renditions, which carry the same language codes.
 */
export interface TrackPick {
  language: string | null;
  ordinal: number;
}

/** The pick for track `index` of `tracks`, or null when it isn't there. */
export function trackPick(tracks: { index: number; language: string | null }[], index: number | null | undefined): TrackPick | null {
  const track = tracks.find((t) => t.index === index);
  if (!track) return null;
  return { language: track.language, ordinal: tracks.filter((t) => t.language === track.language).indexOf(track) };
}
