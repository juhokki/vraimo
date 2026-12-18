import Hls, { PlaylistLevelType, type FragmentLoaderConstructor, type FragmentLoaderContext, type LoaderCallbacks } from "hls.js";
import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from "react";
import { DvbSubtitles } from "../dvbsub";
import { isStreamHandedOff } from "../liveSession";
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
          if (frag.type === PlaylistLevelType.MAIN && typeof frag.sn === "number" && response.data instanceof ArrayBuffer) {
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
  /** Shown while retrying, when not the server's message or "Network error" (spec CHD-13). */
  cause?: string;
}

// Asks the server why a stream failed (e.g. 410 with "Stopped: a recording started"). Fetching the
// playlist also keeps this viewer alive while reconnecting.
async function describeFailure(src: string, decoding: boolean): Promise<Failure> {
  try {
    const res = await fetch(src);
    // The stream is fine but its data couldn't be decoded (often a glitch in the provider's stream): retried like
    // any hiccup; only when the retries run out is this the reason.
    if (res.ok && decoding) {
      return { status: null, message: "This device could not decode the video", explained: false, cause: "Video decoding error" };
    }
    if (res.ok) return { status: null, message: CONNECTION_LOST, explained: false };
    const body = (await res.json().catch(() => null)) as { error?: string } | null;
    const message = body?.error ?? `Stream unavailable (${res.status})`;
    const explained = res.status >= 400 && res.status < 500 && res.status !== 429;
    return { status: res.status, message, explained };
  } catch {
    return { status: null, message: CONNECTION_LOST, explained: false };
  }
}

/** Where a playing stream's state goes: the player component showing it, or nowhere while it is parked. */
interface Sink {
  setWaiting(waiting: boolean): void;
  setReconnecting(reconnecting: boolean): void;
  showError(text: string | null): void;
  onFatal(status: number | null, message: string): void;
  frozen(): boolean;
}

const parkedSink: Sink = {
  setWaiting: () => {},
  setReconnecting: () => {},
  showError: () => {},
  onFatal: () => {},
  frozen: () => false,
};

/**
 * A stream playing in a <video> (and the canvas its subtitles are drawn on), apart from the component showing it,
 * so another player can take it over while it plays (the guide's preview opening the channel page, spec CH-21).
 */
interface Media {
  src: string;
  startPosition: number | undefined;
  video: HTMLVideoElement;
  canvas: HTMLCanvasElement;
  hls: Hls | null;
  subs: DvbSubtitles | null;
  sink: Sink;
  /** The latest state, for the component that takes it over. */
  state: { waiting: boolean; reconnecting: boolean; fatal: { status: number | null; message: string } | null };
  /** Plays the picked audio rendition (hls.js only). */
  applyAudio?: (pick: TrackPick | null | undefined) => void;
  destroy(): void;
}

function createMedia(src: string, startPosition: number | undefined, audio: TrackPick | null | undefined, subtitles: TrackPick | null | undefined): Media {
  const video = document.createElement("video");
  video.playsInline = true;
  const canvas = document.createElement("canvas");
  canvas.className = "player-subtitles";
  canvas.setAttribute("aria-hidden", "true");
  const media: Media = {
    src,
    startPosition,
    video,
    canvas,
    hls: null,
    subs: null,
    sink: parkedSink,
    state: { waiting: true, reconnecting: false, fatal: null },
    destroy: () => {},
  };
  const setWaiting = (waiting: boolean) => {
    media.state.waiting = waiting;
    media.sink.setWaiting(waiting);
  };
  const setReconnecting = (reconnecting: boolean) => {
    media.state.reconnecting = reconnecting;
    media.sink.setReconnecting(reconnecting);
  };
  const fatal = (status: number | null, message: string) => {
    media.state.fatal = { status, message };
    media.sink.onFatal(status, message);
  };

  let disposed = false;
  let attempt = 0;
  let recovering = false;
  // A decoding error was recovered in place since playback last ran; another one is retried with backoff.
  let mediaRetried = false;
  let retryTimer: ReturnType<typeof setTimeout> | undefined;

  // Unexplained errors (network trouble, playlist still fine) are retried with backoff while the last
  // frame stays on screen; a server reason, or running out of attempts, ends playback.
  const recover = async (retry: () => void, stopLoading: () => void, decoding = false) => {
    if (disposed || recovering || media.sink.frozen()) return;
    recovering = true;
    const failure = await describeFailure(src, decoding);
    if (disposed) return;
    if (failure.explained || attempt >= RETRY_DELAYS_MS.length) {
      recovering = false;
      setReconnecting(false);
      media.sink.showError(null);
      stopLoading();
      video.pause();
      fatal(failure.status, failure.message);
      return;
    }
    const cause = failure.cause ?? (failure.status !== null ? failure.message : "Network error");
    media.sink.showError(`Stream error · ${cause} · Reconnecting…`);
    setReconnecting(true);
    retryTimer = setTimeout(() => {
      recovering = false;
      if (!disposed && !media.sink.frozen()) retry();
    }, RETRY_DELAYS_MS[attempt++]);
  };
  // Playing again: hide the overlay, and later hiccups get the full set of attempts.
  const onPlaying = () => {
    attempt = 0;
    mediaRetried = false;
    setReconnecting(false);
    setWaiting(false);
  };
  const onWaiting = () => setWaiting(true);
  const onPause = () => setWaiting(false);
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
    video.removeEventListener("playing", enforceStart);
    video.removeEventListener("playing", onPlaying);
    video.removeEventListener("waiting", onWaiting);
    video.removeEventListener("pause", onPause);
    video.remove();
    canvas.remove();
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
    const onError = () => void recover(load, () => {}, video.error?.code === MediaError.MEDIA_ERR_DECODE);
    video.addEventListener("loadedmetadata", onLoaded);
    video.addEventListener("error", onError);
    load();
    media.destroy = () => {
      cleanup();
      video.removeEventListener("loadedmetadata", onLoaded);
      video.removeEventListener("error", onError);
      video.removeAttribute("src");
      video.load();
    };
    return media;
  }

  if (!Hls.isSupported()) {
    media.destroy = cleanup;
    // Reported once a player shows it (the component's sink is set after this returns).
    media.state.fatal = { status: null, message: "This browser cannot play HLS video" };
    return media;
  }
  const subs = new DvbSubtitles(video, canvas);
  subs.setPick(subtitles ?? null);
  media.subs = subs;
  const hls = new Hls({ startPosition: startPosition ?? -1, fLoader: subtitleLoader(subs) });
  media.hls = hls;
  hls.on(Hls.Events.INIT_PTS_FOUND, (_e, data) => {
    if (data.id === PlaylistLevelType.MAIN) subs.initPts(data.frag.cc, data.initPTS, data.timescale);
  });
  hls.on(Hls.Events.ERROR, (_e, data) => {
    if (!data.fatal) return;
    if (data.type === Hls.ErrorTypes.MEDIA_ERROR) {
      // Recovered in place once; failing again before playing is retried with backoff (CHD-13).
      if (!mediaRetried) {
        mediaRetried = true;
        media.sink.showError("Stream error · Video decoding error");
        hls.recoverMediaError();
      } else {
        void recover(
          () => hls.recoverMediaError(),
          () => hls.stopLoad(),
          true,
        );
      }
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
  let audioPick = audio;
  media.applyAudio = (pick) => {
    audioPick = pick;
    applyAudio(hls, pick);
  };
  hls.on(Hls.Events.AUDIO_TRACKS_UPDATED, () => applyAudio(hls, audioPick));
  hls.loadSource(src);
  hls.attachMedia(video);
  media.destroy = () => {
    cleanup();
    hls.destroy();
    subs.destroy();
  };
  return media;
}

/**
 * A stream whose player went away, kept briefly for the next player of the same stream: the channel page taking over
 * the guide's preview (CH-21, kept in the document so it plays on), or React mounting a player again at once (dev).
 */
let parkedMedia: { media: Media; timer: ReturnType<typeof setTimeout> } | null = null;
let parkingLot: HTMLDivElement | null = null;

function parkMedia(media: Media, handedOff: boolean) {
  if (parkedMedia) {
    clearTimeout(parkedMedia.timer);
    parkedMedia.media.destroy();
  }
  if (handedOff) {
    // Still in the document, so the browser doesn't pause it while it changes pages.
    if (!parkingLot) {
      parkingLot = document.createElement("div");
      parkingLot.setAttribute("aria-hidden", "true");
      parkingLot.style.cssText = "position:fixed;left:0;top:0;width:1px;height:1px;overflow:hidden;opacity:0;pointer-events:none";
      document.body.append(parkingLot);
    }
    parkingLot.append(media.video, media.canvas);
  }
  const timer = setTimeout(
    () => {
      if (parkedMedia?.media !== media) return;
      parkedMedia = null;
      media.destroy();
    },
    handedOff ? 3_000 : 0,
  );
  parkedMedia = { media, timer };
}

function takeParkedMedia(src: string, startPosition: number | undefined): Media | null {
  const p = parkedMedia;
  if (!p || p.media.src !== src || p.media.startPosition !== startPosition) return null;
  clearTimeout(p.timer);
  parkedMedia = null;
  return p.media;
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
  const hostRef = useRef<HTMLDivElement>(null);
  const mediaRef = useRef<Media | null>(null);
  const onVideoRef = useRef(onVideo);
  onVideoRef.current = onVideo;
  const onTimeUpdateRef = useRef(onTimeUpdate);
  onTimeUpdateRef.current = onTimeUpdate;
  const onEndedRef = useRef(onEnded);
  onEndedRef.current = onEnded;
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

  // A layout effect, so a stream handed to another player leaves this one before React removes its element.
  useLayoutEffect(() => {
    const host = hostRef.current!;
    // The guide preview's stream when this player takes it over (CH-21); otherwise a new one.
    const media = takeParkedMedia(src, startPosition) ?? createMedia(src, startPosition, audioRef.current, subtitlesRef.current);
    const { video } = media;
    media.sink = {
      setWaiting,
      setReconnecting,
      showError,
      onFatal: (status, message) => onFatalRef.current(status, message),
      frozen: () => !!frozenRef.current,
    };
    setWaiting(media.state.waiting);
    setReconnecting(media.state.reconnecting);
    host.append(video, media.canvas);
    // A stream taken over plays this player's audio and subtitles.
    media.applyAudio?.(audioRef.current);
    media.subs?.setPick(subtitlesRef.current ?? null);
    const timeUpdate = () => onTimeUpdateRef.current?.(video.currentTime);
    const ended = () => onEndedRef.current?.();
    video.addEventListener("timeupdate", timeUpdate);
    video.addEventListener("ended", ended);
    mediaRef.current = media;
    onVideoRef.current?.(video);
    const failed = media.state.fatal;
    if (failed) media.sink.onFatal(failed.status, failed.message);
    return () => {
      video.removeEventListener("timeupdate", timeUpdate);
      video.removeEventListener("ended", ended);
      onVideoRef.current?.(null);
      mediaRef.current = null;
      media.sink = parkedSink;
      setReconnecting(false);
      showError(null);
      parkMedia(media, isStreamHandedOff(src));
    };
  }, [src, startPosition]);

  // A new audio choice switches the rendition without reloading.
  // Keyed by the choice's fields: the parent passes a new object on every render.
  const audioKey = `${audio?.language}|${audio?.ordinal}`;
  useEffect(() => {
    mediaRef.current?.applyAudio?.(audio);
    // eslint-disable-next-line react-hooks/exhaustive-deps -- audio is read when its fields change (audioKey)
  }, [audioKey]);

  // A new subtitle choice switches what is drawn without reloading.
  const subtitlesKey = subtitles ? `${subtitles.language}|${subtitles.ordinal}` : null;
  useEffect(() => {
    mediaRef.current?.subs?.setPick(subtitles ?? null);
    // eslint-disable-next-line react-hooks/exhaustive-deps -- subtitles is read when its fields change (subtitlesKey)
  }, [subtitlesKey]);

  // Frozen: keep the picture but stop fetching and playing.
  useEffect(() => {
    if (!frozen) return;
    mediaRef.current?.hls?.stopLoad();
    mediaRef.current?.video.pause();
    setReconnecting(false);
    showError(null);
  }, [frozen]);

  return (
    <div className="player">
      {/* The <video> and the subtitle canvas, added by the effect above. */}
      <div ref={hostRef} className="player-media" />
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
