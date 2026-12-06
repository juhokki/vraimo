import { useCallback, useEffect, useState } from "react";

export interface Playback {
  paused: boolean;
  currentTime: number;
  /** Seconds; grows while a recording is still being written, Infinity/NaN for live streams. */
  duration: number;
  muted: boolean;
  volume: number;
  toggle: () => void;
  seek: (seconds: number) => void;
  skip: (delta: number) => void;
  setVolume: (volume: number) => void;
  toggleMute: () => void;
}

const EVENTS = ["play", "pause", "playing", "timeupdate", "durationchange", "loadedmetadata", "volumechange", "emptied"];

// State and actions of a <video> element, for custom player controls.
export function usePlayback(video: HTMLVideoElement | null): Playback {
  const [, setTick] = useState(0);

  useEffect(() => {
    if (!video) return;
    const update = () => setTick((t) => t + 1);
    for (const e of EVENTS) video.addEventListener(e, update);
    return () => {
      for (const e of EVENTS) video.removeEventListener(e, update);
    };
  }, [video]);

  const toggle = useCallback(() => {
    if (!video) return;
    if (video.paused) void video.play().catch(() => {});
    else video.pause();
  }, [video]);

  const seek = useCallback(
    (seconds: number) => {
      if (!video) return;
      const end = Number.isFinite(video.duration) ? video.duration : seconds;
      video.currentTime = Math.min(Math.max(0, seconds), end);
    },
    [video],
  );

  const skip = useCallback((delta: number) => video && seek(video.currentTime + delta), [video, seek]);

  const setVolume = useCallback(
    (volume: number) => {
      if (!video) return;
      video.volume = volume;
      video.muted = volume === 0;
    },
    [video],
  );

  const toggleMute = useCallback(() => {
    if (!video) return;
    // Unmuting at zero volume would stay silent: bring the volume back too.
    if (video.muted && video.volume === 0) video.volume = 1;
    video.muted = !video.muted;
  }, [video]);

  return {
    paused: video?.paused ?? true,
    currentTime: video?.currentTime ?? 0,
    duration: video?.duration ?? NaN,
    muted: video?.muted ?? false,
    volume: video?.volume ?? 1,
    toggle,
    seek,
    skip,
    setVolume,
    toggleMute,
  };
}
