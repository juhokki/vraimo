import type { TrackPick } from "../trackPick";
import { DvbSubDecoder, type DisplaySet } from "./decoder";
import { TsDemuxer, type DvbSubStream, type SubtitlePes } from "./ts";

/** Segments whose subtitle packets are kept (a few minutes' worth), so a new choice shows without reloading. */
const MAX_FRAGMENTS = 60;
/** A page with no time-out stays at most this long. */
const DEFAULT_TIMEOUT_S = 10;
const PTS_WRAP = 2 ** 33;

interface Cue {
  cc: number;
  set: DisplaySet;
}

interface Fragment {
  sn: number;
  /** Discontinuity counter: timestamps are relative to that period's initial PTS. */
  cc: number;
  pes: SubtitlePes[];
  cues: Cue[];
}

/**
 * Draws the DVB subtitles of an hls.js stream on a canvas over the video (spec CHD-15, PLY-09). hls.js drops
 * them, so the player hands every main segment's bytes to `fragmentLoaded`, and the media time of a subtitle
 * comes from hls.js's initial PTS for its discontinuity (`initPts`), which is how it places the video too.
 */
export class DvbSubtitles {
  private demuxer = new TsDemuxer();
  private fragments: Fragment[] = [];
  private initPtsByCc = new Map<number, number>();
  private pick: TrackPick | null = null;
  private stream: DvbSubStream | null = null;
  private decoder: DvbSubDecoder | null = null;
  private last: { sn: number; cc: number } | null = null;
  /** The segment loaded last, to tell whether the next one continues it. */
  private loadedSn: number | null = null;
  private frame = 0;
  private shown: DisplaySet | null = null;
  private layout = "";

  constructor(
    private video: HTMLVideoElement,
    private canvas: HTMLCanvasElement,
  ) {}

  destroy() {
    cancelAnimationFrame(this.frame);
    this.frame = 0;
    this.clear();
  }

  /** The subtitles to show, or null for none. */
  setPick(pick: TrackPick | null) {
    if (pick?.language === this.pick?.language && pick?.ordinal === this.pick?.ordinal) return;
    this.pick = pick;
    this.chooseStream();
  }

  /** Called with each main-playlist segment as it arrives, before hls.js takes the buffer. */
  fragmentLoaded(sn: number, cc: number, bytes: ArrayBuffer) {
    const previous = this.loadedSn;
    this.loadedSn = sn;
    const pes = this.demuxer.push(new Uint8Array(bytes), previous === sn - 1);
    const fragment: Fragment = { sn, cc, pes, cues: [] };
    const at = this.fragments.findIndex((f) => f.sn >= sn);
    if (at < 0) this.fragments.push(fragment);
    else this.fragments.splice(at, this.fragments[at].sn === sn ? 1 : 0, fragment);
    // Keep the segments nearest to the one just loaded (playback may have jumped).
    while (this.fragments.length > MAX_FRAGMENTS) {
      const first = this.fragments[0];
      const lastFragment = this.fragments[this.fragments.length - 1];
      if (sn - first.sn > lastFragment.sn - sn) this.fragments.shift();
      else this.fragments.pop();
    }
    // The program table may have changed, or the first one just arrived.
    if (!this.chooseStream()) this.decode(fragment);
  }

  /** hls.js found the initial PTS of a discontinuity (INIT_PTS_FOUND for the main playlist). */
  initPts(cc: number, baseTime: number, timescale: number) {
    this.initPtsByCc.set(cc, (baseTime * 90000) / timescale);
  }

  /** Picks the stream for the current choice. Returns true when it changed (and everything was decoded again). */
  private chooseStream(): boolean {
    const pick = this.pick;
    const candidates = pick ? this.demuxer.streams.filter((s) => s.language === pick.language) : [];
    const stream = pick ? (candidates[pick.ordinal] ?? candidates[0] ?? null) : null;
    const same =
      stream?.pid === this.stream?.pid &&
      stream?.compositionPageId === this.stream?.compositionPageId &&
      stream?.ancillaryPageId === this.stream?.ancillaryPageId;
    if (same) return false;
    this.stream = stream;
    this.decoder = stream ? new DvbSubDecoder(stream.compositionPageId, stream.ancillaryPageId) : null;
    this.last = null;
    for (const f of this.fragments) {
      f.cues = [];
      this.decode(f);
    }
    this.shown = null;
    this.clear();
    if (stream && !this.frame) this.frame = requestAnimationFrame(this.tick);
    return true;
  }

  private decode(fragment: Fragment) {
    const { decoder, stream } = this;
    if (!decoder || !stream) return;
    // Display sets build on earlier segments: start over unless this one follows the last decoded one.
    if (!this.last || this.last.sn + 1 !== fragment.sn || this.last.cc !== fragment.cc) decoder.reset();
    this.last = { sn: fragment.sn, cc: fragment.cc };
    fragment.cues = [];
    for (const pes of fragment.pes) {
      if (pes.pid !== stream.pid) continue;
      for (const set of decoder.decode(pes.data, pes.pts)) fragment.cues.push({ cc: fragment.cc, set });
    }
  }

  /** Media time of a cue, or null while its discontinuity's initial PTS isn't known. */
  private startOf(cue: Cue): number | null {
    const base = this.initPtsByCc.get(cue.cc);
    if (base === undefined) return null;
    let pts = cue.set.pts;
    while (pts - base > PTS_WRAP / 2) pts -= PTS_WRAP;
    while (base - pts > PTS_WRAP / 2) pts += PTS_WRAP;
    return (pts - base) / 90000;
  }

  private active(t: number): DisplaySet | null {
    let best: { start: number; set: DisplaySet } | null = null;
    for (const f of this.fragments) {
      for (const cue of f.cues) {
        const start = this.startOf(cue);
        if (start === null || start > t + 0.02) continue;
        if (!best || start >= best.start) best = { start, set: cue.set };
      }
    }
    if (!best || !best.set.regions.length) return null;
    return t < best.start + (best.set.timeout || DEFAULT_TIMEOUT_S) ? best.set : null;
  }

  private tick = () => {
    if (!this.stream) {
      this.frame = 0;
      return;
    }
    this.frame = requestAnimationFrame(this.tick);
    const set = this.active(this.video.currentTime);
    const { clientWidth, clientHeight, videoWidth, videoHeight } = this.video;
    const layout = `${clientWidth}x${clientHeight}:${videoWidth}x${videoHeight}:${devicePixelRatio}`;
    if (set === this.shown && layout === this.layout) return;
    this.shown = set;
    this.layout = layout;
    this.draw(set);
  };

  private clear() {
    const ctx = this.canvas.getContext("2d");
    ctx?.clearRect(0, 0, this.canvas.width, this.canvas.height);
  }

  private draw(set: DisplaySet | null) {
    const { canvas, video } = this;
    const dpr = devicePixelRatio || 1;
    const width = Math.round(video.clientWidth * dpr);
    const height = Math.round(video.clientHeight * dpr);
    if (canvas.width !== width || canvas.height !== height) {
      canvas.width = width;
      canvas.height = height;
    }
    const ctx = canvas.getContext("2d");
    if (!ctx) return;
    ctx.clearRect(0, 0, width, height);
    if (!set || !video.videoWidth || !video.videoHeight) return;
    // The picture inside the element (object-fit: contain); the subtitle display covers the whole picture.
    const scale = Math.min(width / video.videoWidth, height / video.videoHeight);
    const pw = video.videoWidth * scale;
    const ph = video.videoHeight * scale;
    const sx = pw / set.width;
    const sy = ph / set.height;
    const ox = (width - pw) / 2;
    const oy = (height - ph) / 2;
    ctx.imageSmoothingEnabled = true;
    ctx.imageSmoothingQuality = "high";
    for (const region of set.regions) {
      const bitmap = document.createElement("canvas");
      bitmap.width = region.image.width;
      bitmap.height = region.image.height;
      bitmap.getContext("2d")!.putImageData(region.image, 0, 0);
      ctx.drawImage(bitmap, ox + region.x * sx, oy + region.y * sy, region.image.width * sx, region.image.height * sy);
    }
  }
}
