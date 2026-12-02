import { useEffect, useState } from "react";
import { audioTrackLabels, subtitleTrackLabels } from "../trackLabel";
import type { AudioTrack, SubtitleTrack } from "../types";

export interface TrackChoice {
  /** Present when the audio choice was offered. */
  audio?: number;
  /** Present when the subtitle choice was offered; null = off. */
  subtitles?: number | null;
}

interface Props {
  channelName: string;
  /**
   * "settings": opened with the header button (spec CHD-15).
   * "first-time": opened by itself for a channel without saved preferences (spec CHD-17).
   */
  mode: "settings" | "first-time";
  /** Offer the audio choice only when given (the channel has several tracks). */
  audio?: { tracks: AudioTrack[]; selected: number };
  /** Offer the subtitle choice only when given. */
  subtitles?: { tracks: SubtitleTrack[]; selected: number | null };
  /** This channel is being recorded: an audio change only affects the next recording. */
  recordingHere?: boolean;
  onSave: (choice: TrackChoice) => Promise<void>;
  onClose: () => void;
}

/** A channel's audio and subtitle choices (saved on the server, shared by all devices and viewers). */
export default function TrackPrefsDialog({
  channelName,
  mode,
  audio,
  subtitles,
  recordingHere = false,
  onSave,
  onClose,
}: Props) {
  const [audioChoice, setAudioChoice] = useState(audio?.selected ?? 0);
  const [subChoice, setSubChoice] = useState<number | null>(subtitles?.selected ?? null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const audioLabels = audio ? audioTrackLabels(audio.tracks) : [];
  const subLabels = subtitles ? subtitleTrackLabels(subtitles.tracks) : [];
  const firstTime = mode === "first-time";

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && !saving && onClose();
    document.addEventListener("keydown", onKey);
    document.body.classList.add("no-scroll");
    return () => {
      document.removeEventListener("keydown", onKey);
      document.body.classList.remove("no-scroll");
    };
  }, [saving, onClose]);

  async function save() {
    setSaving(true);
    setError(null);
    try {
      await onSave({
        ...(audio ? { audio: audioChoice } : {}),
        ...(subtitles ? { subtitles: subChoice } : {}),
      });
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
      setSaving(false);
    }
  }

  return (
    <div className="dialog-backdrop" onClick={() => !saving && onClose()}>
      <div
        className="dialog track-prefs"
        role="dialog"
        aria-modal="true"
        aria-labelledby="track-prefs-title"
        onClick={(e) => e.stopPropagation()}
      >
        <h2 id="track-prefs-title">Audio &amp; subtitles</h2>
        {firstTime ? (
          <p className="muted small">
            {channelName} has{" "}
            {audio && subtitles ? "several audio tracks and subtitles" : audio ? "several audio tracks" : "subtitles"}. Your
            choice is saved for this channel on all devices and can be changed later with the settings button.
          </p>
        ) : (
          <p className="muted small">{channelName}</p>
        )}

        {audio && (
          <fieldset className="track-prefs-group" disabled={saving}>
            <legend>Audio</legend>
            {audio.tracks.map((t, i) => (
              <label key={t.index} className="track-prefs-option">
                <input type="radio" name="audio" checked={audioChoice === t.index} onChange={() => setAudioChoice(t.index)} />
                <span>{audioLabels[i]}</span>
              </label>
            ))}
            <p className="muted small">
              Used for everyone watching and for recordings of this channel.
              {recordingHere && " Audio applies to the next recording."}
            </p>
          </fieldset>
        )}

        {subtitles && (
          <fieldset className="track-prefs-group" disabled={saving}>
            <legend>Subtitles</legend>
            <label className="track-prefs-option">
              <input type="radio" name="subtitles" checked={subChoice === null} onChange={() => setSubChoice(null)} />
              <span>Off</span>
            </label>
            {subtitles.tracks.map((t, i) => (
              <label key={t.index} className="track-prefs-option">
                <input type="radio" name="subtitles" checked={subChoice === t.index} onChange={() => setSubChoice(t.index)} />
                <span>{subLabels[i]}</span>
              </label>
            ))}
            <p className="muted small">Subtitles are drawn into the picture for everyone watching this channel.</p>
          </fieldset>
        )}

        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
        <div className="dialog-actions">
          <button type="button" className="btn" onClick={onClose} disabled={saving}>
            {firstTime ? "Not now" : "Cancel"}
          </button>
          <button type="button" className="btn btn-primary" onClick={save} disabled={saving} autoFocus>
            {saving ? "Saving…" : "Save"}
          </button>
        </div>
      </div>
    </div>
  );
}
