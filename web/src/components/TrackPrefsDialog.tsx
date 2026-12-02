import { useEffect, useState } from "react";
import { audioTrackLabels, subtitleTrackLabels } from "../trackLabel";
import type { AudioTrack, SubtitleTrack } from "../types";

export interface TrackChoice {
  /** Present when the audio question was asked. */
  audio?: number;
  /** Present when the subtitle question was asked; null = off. */
  subtitles?: number | null;
}

interface Props {
  channelName: string;
  /** Ask about audio only when given (the channel has several tracks and no saved preference). */
  audio?: { tracks: AudioTrack[]; selected: number };
  /** Ask about subtitles only when given. */
  subtitles?: { tracks: SubtitleTrack[]; selected: number | null };
  onSave: (choice: TrackChoice) => Promise<void>;
  onClose: () => void;
}

/** First-time prompt for a channel's audio and subtitle preferences (saved on the server, shared by all devices). */
export default function TrackPrefsDialog({ channelName, audio, subtitles, onSave, onClose }: Props) {
  const [audioChoice, setAudioChoice] = useState(audio?.selected ?? 0);
  const [subChoice, setSubChoice] = useState<number | null>(subtitles?.selected ?? null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const audioLabels = audio ? audioTrackLabels(audio.tracks) : [];
  const subLabels = subtitles ? subtitleTrackLabels(subtitles.tracks) : [];

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && !saving && onClose();
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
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
        <p className="muted small">
          {channelName} has {audio && subtitles ? "several audio tracks and subtitles" : audio ? "several audio tracks" : "subtitles"}.
          Your choice is saved for this channel on all devices and can be changed below the player.
        </p>

        {audio && (
          <fieldset className="track-prefs-group">
            <legend>Audio</legend>
            {audio.tracks.map((t, i) => (
              <label key={t.index} className="track-prefs-option">
                <input type="radio" name="audio" checked={audioChoice === t.index} onChange={() => setAudioChoice(t.index)} />
                <span>{audioLabels[i]}</span>
              </label>
            ))}
          </fieldset>
        )}

        {subtitles && (
          <fieldset className="track-prefs-group">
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
            Not now
          </button>
          <button type="button" className="btn btn-primary" onClick={save} disabled={saving} autoFocus>
            {saving ? "Saving…" : "Save"}
          </button>
        </div>
      </div>
    </div>
  );
}
