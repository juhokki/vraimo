import Hls, { type FragmentLoaderConstructor, type FragmentLoaderContext, type LoaderCallbacks } from "hls.js";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { DvbSubtitles } from "../dvbsub";
import type { TrackPick } from "../trackPick";

/** Waits before each reconnect attempt: about 30 s in all before giving up (spec CHD-13). */
const RETRY_DELAYS_MS = [1_000, 2_000, 4_000, 8_000, 15_000];
const CONNECTION_LOST = "Connection to the stream was lost";
/** How long a stream error message stays (spec CHD-13). */
const ERROR_MESSAGE_MS = 3_000;

interface Props {
  src: string;
  /** Seconds to start from; omit to start at the live edge. */
  startPosition?: number;
  /** Playback failed for good: the server stopped the stream, or reconnecting gave up. */
  onFatal: (status: number | null, message: string) => void;
  onTimeUpdate?: (seconds: number) => void;
  onEnded?: () => void;
  /** Stop loading and pause, keeping the last frame on screen (e.g. behind a notice). */
  frozen?: boolean;
  /** Show the loading indicator anyway, e.g. while the caller restarts the stream. */
  loading?: boolean;
  /** Shown over the video, e.g. the caller's notice after a failure. */
  overlay?: ReactNode;
  /** Receives the <video> element (null when it goes), so custom controls can drive it. */
  onVideo?: (video: HTMLVideoElement | null) => void;
  /** Audio rendition to play (spec CHD-15, PLY-09); null = the stream's default. Switches at once. */
  audio?: TrackPick | null;
  /** DVB subtitles to draw over the video (spec CHD-15, PLY-09); null = none. Switches without reloading. */
  subtitles?: TrackPick | null;
  /** Show a short message whenever the stream errors and playback carries on (spec CHD-13): the full players. */
  errorMessages?: boolean;
}

/** Video on its way (spec PC-08): the one loading indicator of every player, centred over it, without text. */
export function VideoLoading() {
  return (
    <div className="video-loading" role="status" aria-label="Loading">
      <span className="spinner spinner-video" aria-hidden="true" />
    </div>
  );
}

/**
 * Whether the player can draw subtitles: only with hls.js, which hands us the segments. The browser's native HLS
 * player (the fallback) can't draw DVB subtitles.
 */
export const canShowSubtitles = () => Hls.isSupported();

/** hls.js's default loader, also passing each main-playlist segment to the subtitle decoder before hls.js takes it. */
function subtitleLoader(subs: DvbSubtitles): FragmentLoaderConstructor {
  const Base = Hls.DefaultConfig.loader as unknown as FragmentLoaderConstructor;
  return class extends Base {
    load(context: FragmentLoaderContext, config: Parameters<InstanceType<FragmentLoaderConstructor>["load"]>[1], callbacks: LoaderCallbacks<FragmentLoaderContext>) {
      super.load(context, config, {
        ...callbacks,
        onSuccess: (response, stats, ctx, details) => {
          const { frag } = ctx;
          if (frag.type === "main" && typeof frag.sn === "number" && response.data instanceof ArrayBuffer) {
            try {
              subs.fragmentLoaded(frag.sn, frag.cc, response.data);
            } catch (err) {
              console.warn("DVB subtitles: segment skipped", err);
            }
          }
          callbacks.onSuccess(response, stats, ctx, details);
        },
      });
    }
  };
}

/** Switches hls.js to the picked audio rendition, if the stream has it. */
function applyAudio(hls: Hls, pick: TrackPick | null | undefined) {
  if (!pick) return;
  const tracks = hls.audioTracks;
  const candidates = pick.language === null ? tracks : tracks.filter((t) => t.lang === pick.language);
  const track = candidates[pick.ordinal] ?? candidates[0];
  const index = track ? tracks.indexOf(track) : -1;
  if (index >= 0 && hls.audioTrack !== index) hls.audioTrack = index;
}

interface Failure {
  status: number | null;
  message: string;
  /** The server gave a reason (4xx): don't retry. Otherwise it was a hiccup worth retrying. */
  explained: boolean;
}

// Asks the server why a stream failed (e.g. 410 with "Stopped: a recording started"). Fetching the
// playlist also keeps this viewer alive while reconnecting.
async function describeFailure(src: string): Promise<Failure> {
  try {
    const res = await fetch(src);
    if (res.ok) return { status: null, message: CONNECTION_LOST, explained: false };
    const body = await res.json().catch(() => null);
    const message = body?.error ?? `Stream unavailable (${res.status})`;
    const explained = res.status >= 400 && res.status < 500 && res.status !== 429;
    return { status: res.status, message, explained };
  } catch {
    return { status: null, message: CONNECTION_LOST, explained: false };
  }
}

export default function VideoPlayer({
  src,
  startPosition,
  onFatal,
  onTimeUpdate,
  onEnded,
  frozen,
  loading,
  overlay,
  onVideo,
  audio,
  subtitles,
  errorMessages,
}: Props) {
  const audioRef = useRef(audio);
  audioRef.current = audio;
  const subtitlesRef = useRef(subtitles);
  subtitlesRef.current = subtitles;
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const subsRef = useRef<DvbSubtitles | null>(null);
  const videoRef = useRef<HTMLVideoElement>(null);
  const onVideoRef = useRef(onVideo);
  onVideoRef.current = onVideo;
  useEffect(() => {
    onVideoRef.current?.(videoRef.current);
    return () => onVideoRef.current?.(null);
  }, []);
  const hlsRef = useRef<Hls | null>(null);
  const onFatalRef = useRef(onFatal);
  onFatalRef.current = onFatal;
  const frozenRef = useRef(frozen);
  frozenRef.current = frozen;
  const [reconnecting, setReconnecting] = useState(false);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const errorTimer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const errorMessagesRef = useRef(errorMessages);
  errorMessagesRef.current = errorMessages;
  // A newer message replaces the shown one and gets its own 3 seconds.
  const showError = (text: string | null) => {
    clearTimeout(errorTimer.current);
    if (text === null || !errorMessagesRef.current) {
      setErrorMessage(null);
      return;
    }
    setErrorMessage(text);
    errorTimer.current = setTimeout(() => setErrorMessage(null), ERROR_MESSAGE_MS);
  };
  useEffect(() => () => clearTimeout(errorTimer.current), []);
  // Playing is wanted but the video waits for media: the first picture, or more after a stall (PC-08).
  const [waiting, setWaiting] = useState(true);

  useEffect(() => {
    const video = videoRef.current!;
    let disposed = false;
    let attempt = 0;
    let recovering = false;
    let retryTimer: ReturnType<typeof setTimeout> | undefined;

    // Unexplained errors (network trouble, playlist still fine) are retried with backoff while the last
    // frame stays on screen; a server reason, or running out of attempts, ends playback.
    const recover = async (retry: () => void, stopLoading: () => void) => {
      if (disposed || recovering || frozenRef.current) return;
      recovering = true;
      const failure = await describeFailure(src);
      if (disposed) return;
      if (failure.explained || attempt >= RETRY_DELAYS_MS.length) {
        recovering = false;
        setReconnecting(false);
        showError(null);
        stopLoading();
        video.pause();
        onFatalRef.current(failure.status, failure.message);
        return;
      }
      showError(`Stream error · ${failure.status !== null ? failure.message : "Network error"} · Reconnecting…`);
      setReconnecting(true);
      retryTimer = setTimeout(() => {
        recovering = false;
        if (!disposed && !frozenRef.current) retry();
      }, RETRY_DELAYS_MS[attempt++]);
    };
    // Playing again: hide the overlay, and later hiccups get the full set of attempts.
    const onPlaying = () => {
      attempt = 0;
      setReconnecting(false);
      setWaiting(false);
    };
    const onWaiting = () => setWaiting(true);
    const onPause = () => setWaiting(false);
    setWaiting(true);
    video.addEventListener("playing", onPlaying);
    video.addEventListener("waiting", onWaiting);
    video.addEventListener("pause", onPause);

    // Without a user gesture (e.g. after a page reload) browsers only allow muted autoplay.
    const autoplay = () =>
      video.play().catch((err: DOMException) => {
        if (disposed || err.name !== "NotAllowedError") return;
        video.muted = true;
        void video.play().catch(() => {});
      });

    // Growing playlists look "live", so players may jump to the newest segment; pull back to the requested start.
    const enforceStart = () => {
      if (startPosition !== undefined && Math.abs(video.currentTime - startPosition) > 3) {
        video.currentTime = startPosition;
      }
    };
    video.addEventListener("playing", enforceStart, { once: true });
    const cleanup = () => {
      disposed = true;
      clearTimeout(retryTimer);
      setReconnecting(false);
      showError(null);
      video.removeEventListener("playing", enforceStart);
      video.removeEventListener("playing", onPlaying);
      video.removeEventListener("waiting", onWaiting);
      video.removeEventListener("pause", onPause);
    };

    // Prefer hls.js: native HLS (now also in Chrome/Edge) treats growing playlists as live and starts at the end.
    if (!Hls.isSupported() && video.canPlayType("application/vnd.apple.mpegurl")) {
      const load = () => {
        video.src = src;
        video.load();
      };
      const onLoaded = () => {
        if (startPosition !== undefined) video.currentTime = startPosition;
        void autoplay();
      };
      const onError = () => void recover(load, () => {});
      video.addEventListener("loadedmetadata", onLoaded);
      video.addEventListener("error", onError);
      load();
      return () => {
        cleanup();
        video.removeEventListener("loadedmetadata", onLoaded);
        video.removeEventListener("error", onError);
        video.removeAttribute("src");
        video.load();
      };
    }

    if (!Hls.isSupported()) {
      cleanup();
      onFatalRef.current(null, "This browser cannot play HLS video");
      return;
    }
    const subs = new DvbSubtitles(video, canvasRef.current!);
    subs.setPick(subtitlesRef.current ?? null);
    subsRef.current = subs;
    const hls = new Hls({ startPosition: startPosition ?? -1, fLoader: subtitleLoader(subs) });
    hlsRef.current = hls;
    hls.on(Hls.Events.INIT_PTS_FOUND, (_e, data) => {
      if (data.id === "main") subs.initPts(data.frag.cc, data.initPTS, data.timescale);
    });
    hls.on(Hls.Events.ERROR, (_e, data) => {
      if (!data.fatal) return;
      if (data.type === Hls.ErrorTypes.MEDIA_ERROR) {
        showError("Stream error · Video decoding error");
        hls.recoverMediaError();
        return;
      }
      void recover(
        () => hls.startLoad(),
        () => hls.stopLoad(),
      );
    });
    // New data arrived: the connection works again, even before playback resumes.
    hls.on(Hls.Events.FRAG_BUFFERED, () => {
      if (!recovering) setReconnecting(false);
    });
    hls.on(Hls.Events.MANIFEST_PARSED, () => void autoplay());
    // The audio renditions are known: play the chosen one.
    hls.on(Hls.Events.AUDIO_TRACKS_UPDATED, () => applyAudio(hls, audioRef.current));
    hls.loadSource(src);
    hls.attachMedia(video);
    return () => {
      cleanup();
      hlsRef.current = null;
      hls.destroy();
      subsRef.current = null;
      subs.destroy();
    };
  }, [src, startPosition]);

  // A new audio choice switches the rendition without reloading.
  useEffect(() => {
    if (hlsRef.current) applyAudio(hlsRef.current, audio);
  }, [audio?.language, audio?.ordinal]);

  // A new subtitle choice switches what is drawn without reloading.
  useEffect(() => {
    subsRef.current?.setPick(subtitles ?? null);
  }, [subtitles?.language, subtitles?.ordinal, !subtitles]);

  // Frozen: keep the picture but stop fetching and playing.
  useEffect(() => {
    if (!frozen) return;
    hlsRef.current?.stopLoad();
    videoRef.current?.pause();
    setReconnecting(false);
    showError(null);
  }, [frozen]);

  return (
    <div className="player">
      <video
        ref={videoRef}
        playsInline
        onTimeUpdate={onTimeUpdate ? (e) => onTimeUpdate(e.currentTarget.currentTime) : undefined}
        onEnded={onEnded}
      />
      <canvas ref={canvasRef} className="player-subtitles" aria-hidden="true" />
      {(loading || ((waiting || reconnecting) && !frozen)) && <VideoLoading />}
      {errorMessage && !frozen && (
        <div className="player-error-message" role="status">
          {errorMessage}
        </div>
      )}
      {overlay && <div className="player-overlay">{overlay}</div>}
    </div>
  );
}
