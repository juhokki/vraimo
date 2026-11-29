import Hls from "hls.js";
import { useEffect, useRef } from "react";

interface Props {
  src: string;
  /** Seconds to start from; omit to start at the live edge. */
  startPosition?: number;
  onFatal: (status: number | null, message: string) => void;
  onTimeUpdate?: (seconds: number) => void;
  onEnded?: () => void;
}

// Asks the server why a stream failed (e.g. 410 with "Stopped: a scheduled recording started").
async function describeFailure(src: string): Promise<{ status: number | null; message: string }> {
  try {
    const res = await fetch(src);
    if (res.ok) return { status: null, message: "Playback error" };
    const body = await res.json().catch(() => null);
    return { status: res.status, message: body?.error ?? `Stream unavailable (${res.status})` };
  } catch {
    return { status: null, message: "Network error" };
  }
}

export default function VideoPlayer({ src, startPosition, onFatal, onTimeUpdate, onEnded }: Props) {
  const videoRef = useRef<HTMLVideoElement>(null);
  const onFatalRef = useRef(onFatal);
  onFatalRef.current = onFatal;

  useEffect(() => {
    const video = videoRef.current!;
    let disposed = false;
    const fail = async () => {
      const { status, message } = await describeFailure(src);
      if (!disposed) onFatalRef.current(status, message);
    };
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
    const cleanupEnforce = () => video.removeEventListener("playing", enforceStart);

    // Prefer hls.js: native HLS (now also in Chrome/Edge) treats growing playlists as live and starts at the end.
    if (!Hls.isSupported() && video.canPlayType("application/vnd.apple.mpegurl")) {
      video.src = src;
      const onLoaded = () => {
        if (startPosition !== undefined) video.currentTime = startPosition;
        void autoplay();
      };
      const onError = () => void fail();
      video.addEventListener("loadedmetadata", onLoaded, { once: true });
      video.addEventListener("error", onError);
      return () => {
        disposed = true;
        cleanupEnforce();
        video.removeEventListener("loadedmetadata", onLoaded);
        video.removeEventListener("error", onError);
        video.removeAttribute("src");
        video.load();
      };
    }

    if (!Hls.isSupported()) {
      cleanupEnforce();
      onFatalRef.current(null, "This browser cannot play HLS video");
      return;
    }
    const hls = new Hls({ startPosition: startPosition ?? -1 });
    hls.on(Hls.Events.ERROR, (_e, data) => {
      if (!data.fatal) return;
      if (data.type === Hls.ErrorTypes.MEDIA_ERROR) {
        hls.recoverMediaError();
        return;
      }
      hls.destroy();
      void fail();
    });
    hls.on(Hls.Events.MANIFEST_PARSED, () => void autoplay());
    hls.loadSource(src);
    hls.attachMedia(video);
    return () => {
      disposed = true;
      cleanupEnforce();
      hls.destroy();
    };
  }, [src, startPosition]);

  return (
    <div className="player">
      <video
        ref={videoRef}
        controls
        playsInline
        onTimeUpdate={onTimeUpdate ? (e) => onTimeUpdate(e.currentTarget.currentTime) : undefined}
        onEnded={onEnded}
      />
    </div>
  );
}
