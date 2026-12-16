import { createHash } from "node:crypto";

/**
 * Drops stretches of a live MPEG-TS stream that the provider sends a second time.
 *
 * Providers sometimes jump back and send again the last 10–35 s of a channel. Passed on, players show it twice, and
 * as it arrives on top of the live stream, the stream falls further behind real time each time (until the MPEG-TS
 * fanout skips ahead, see tsFanout.ts). The video is the provider's own, byte for byte, so a repeat shows as a
 * keyframe that was already sent.
 *
 * The stream is cut into groups, each starting where a video frame starts (with the audio and other packets that
 * arrive alongside it). A group is let through or held back once its video frame is complete. A keyframe seen
 * before, further back than the previous keyframe, starts a repeat: from there the channel's audio, video and
 * subtitle packets are dropped until a keyframe that wasn't seen before, where the stream continues. Tables (PAT,
 * PMT and the like) always pass. A keyframe equal to the previous one is a still picture, not a repeat.
 */

const PACKET = 188;
const SYNC = 0x47;
/** Keyframes remembered to recognise a repeat (minutes of video at usual keyframe intervals). */
const KEYFRAMES_KEPT = 600;
/** Smaller keyframes (e.g. a black picture) are too alike to tell a repeat by. */
const MIN_KEYFRAME_BYTES = 4_000;
/** A repeat that lasts longer than this is let through: better a repeat than a channel that stays silent. */
const MAX_REPEAT_MS = 120_000;
/** A video frame bigger than this isn't hashed (it would only use memory). */
const MAX_FRAME_BYTES = 8 * 1024 * 1024;
/** PMT stream types of video (MPEG-2, H.264, HEVC). */
const VIDEO_TYPES = new Map([
  [0x02, "mpeg2"],
  [0x1b, "h264"],
  [0x24, "hevc"],
]);

type VideoCodec = "mpeg2" | "h264" | "hevc";

export class RepeatFilter {
  private leftover: Buffer | null = null;
  private pmtPid: number | null = null;
  /** The channel's audio, video and subtitle streams (from the PMT): what a repeat drops. */
  private esPids = new Set<number>();
  private videoPid: number | null = null;
  private videoCodec: VideoCodec | null = null;

  /** Packets since the current video frame started; null until the first frame starts. */
  private held: Buffer[] | null = null;
  /** The current video frame's data (without its PES header), its PTS and whether it was flagged random access. */
  private frame: Buffer[] = [];
  private frameBytes = 0;
  private framePts: number | null = null;
  private frameRandomAccess = false;

  /** Keyframe hash -> index of when it was last let through. */
  private keyframes = new Map<string, number>();
  private keyframeOrder: string[] = [];
  private keyframeIndex = 0;
  /** PTS of the last keyframe let through. */
  private lastKeyframePts: number | null = null;

  private repeating: { since: number; firstPts: number | null; lastPts: number | null; bytes: number } | null = null;

  /** @param label Names the stream in the log. */
  constructor(private label: string) {}

  /** Takes the provider's data, in chunks of any size; returns what to pass on. */
  push(chunk: Buffer): Buffer {
    let data = this.leftover ? Buffer.concat([this.leftover, chunk]) : chunk;
    let start = 0;
    while (start < data.length && data[start] !== SYNC) start++;
    const usable = data.length - start - ((data.length - start) % PACKET);
    this.leftover = usable < data.length - start ? Buffer.from(data.subarray(start + usable)) : null;
    data = data.subarray(start, start + usable);

    const out: Buffer[] = [];
    for (let off = 0; off < data.length; off += PACKET) {
      const packet = Buffer.from(data.subarray(off, off + PACKET));
      if (packet[0] !== SYNC) continue;
      const pid = ((packet[1] & 0x1f) << 8) | packet[2];
      const unitStart = (packet[1] & 0x40) !== 0;
      if (pid === this.videoPid && unitStart) this.endFrame(out);
      this.inspect(packet, pid, unitStart);
      if (this.held) this.held.push(packet);
      else out.push(packet);
    }
    return Buffer.concat(out);
  }

  /** The video frame being collected is complete: decide about its group and pass it on or drop it. */
  private endFrame(out: Buffer[]): void {
    const held = this.held;
    this.held = [];
    if (held === null) return;
    const drop = this.decide();
    for (const p of held) {
      if (drop && this.esPids.has(((p[1] & 0x1f) << 8) | p[2])) continue;
      out.push(p);
    }
  }

  /** Whether the group of the frame just completed is part of a repeat. */
  private decide(): boolean {
    const frameBytes = this.frameBytes;
    const pts = this.framePts;
    const keyframe =
      frameBytes >= MIN_KEYFRAME_BYTES &&
      frameBytes <= MAX_FRAME_BYTES &&
      (this.frameRandomAccess || isKeyframe(Buffer.concat(this.frame), this.videoCodec));
    const hash = keyframe ? createHash("sha1").update(Buffer.concat(this.frame)).digest("hex") : null;
    this.frame = [];
    this.frameBytes = 0;

    const r = this.repeating;
    if (r) {
      const seen = hash !== null && this.keyframes.has(hash);
      if (hash !== null && !seen) {
        this.endRepeat(pts);
      } else if (Date.now() - r.since > MAX_REPEAT_MS) {
        console.warn(`[live] ${this.label}: still repeating after ${MAX_REPEAT_MS / 1000} s; letting the stream through`);
        this.repeating = null;
      } else {
        if (pts !== null) {
          r.firstPts ??= pts;
          r.lastPts = pts;
        }
        r.bytes += frameBytes;
        return true;
      }
    } else if (hash !== null) {
      const seenAt = this.keyframes.get(hash);
      if (seenAt !== undefined && seenAt < this.keyframeIndex - 1) {
        this.repeating = { since: Date.now(), firstPts: pts, lastPts: pts, bytes: frameBytes };
        const back = pts !== null && this.lastKeyframePts !== null ? ` (its timestamps ${timeStep(this.lastKeyframePts, pts)} since the last keyframe)` : "";
        console.log(`[live] ${this.label}: the provider is sending the stream again from ${this.keyframeIndex - seenAt} keyframes back${back}; skipping the repeat`);
        return true;
      }
    }

    if (hash !== null) {
      if (pts !== null) this.lastKeyframePts = pts;
      this.keyframeIndex++;
      if (!this.keyframes.has(hash)) this.keyframeOrder.push(hash);
      this.keyframes.set(hash, this.keyframeIndex);
      while (this.keyframeOrder.length > KEYFRAMES_KEPT) this.keyframes.delete(this.keyframeOrder.shift()!);
    }
    return false;
  }

  private endRepeat(nextPts: number | null): void {
    const r = this.repeating!;
    this.repeating = null;
    const span = r.firstPts !== null && r.lastPts !== null ? ` covering ${(ptsDiff(r.firstPts, r.lastPts) / 90_000).toFixed(1)} s of video` : "";
    const next = nextPts !== null && r.lastPts !== null ? `; the stream continues with timestamps ${timeStep(r.lastPts, nextPts)}` : "";
    console.log(
      `[live] ${this.label}: skipped a repeat of ${(r.bytes / 1024 / 1024).toFixed(1)} MB of video${span} ` +
        `after ${((Date.now() - r.since) / 1000).toFixed(1)} s${next}`,
    );
  }

  /** Reads the PAT and PMT, and the video frames' data and PTS. */
  private inspect(p: Buffer, pid: number, unitStart: boolean): void {
    const adaptation = (p[3] >> 4) & 0x3;
    let payload = 4;
    let randomAccess = false;
    if (adaptation & 0x2) {
      if (p[4] > 0) randomAccess = (p[5] & 0x40) !== 0;
      payload = 5 + p[4];
    }
    if (!(adaptation & 0x1) || payload >= PACKET) return;

    if (pid === 0 && unitStart) {
      const table = payload + 1 + p[payload];
      if (p[table] !== 0x00) return;
      const end = Math.min(table + 3 + (((p[table + 1] & 0x0f) << 8) | p[table + 2]) - 4, PACKET);
      for (let i = table + 8; i + 4 <= end; i += 4) {
        const program = (p[i] << 8) | p[i + 1];
        if (program !== 0) {
          this.pmtPid = ((p[i + 2] & 0x1f) << 8) | p[i + 3];
          break;
        }
      }
      return;
    }
    if (pid === this.pmtPid && unitStart) {
      const table = payload + 1 + p[payload];
      if (p[table] !== 0x02) return;
      const end = Math.min(table + 3 + (((p[table + 1] & 0x0f) << 8) | p[table + 2]) - 4, PACKET);
      const es = new Set<number>();
      let video: number | null = null;
      let codec: VideoCodec | null = null;
      let i = table + 12 + (((p[table + 10] & 0x0f) << 8) | p[table + 11]);
      while (i + 5 <= end) {
        const esPid = ((p[i + 1] & 0x1f) << 8) | p[i + 2];
        es.add(esPid);
        const type = VIDEO_TYPES.get(p[i]) as VideoCodec | undefined;
        if (type && video === null) {
          video = esPid;
          codec = type;
        }
        i += 5 + (((p[i + 3] & 0x0f) << 8) | p[i + 4]);
      }
      this.esPids = es;
      if (video !== this.videoPid) {
        // Another video stream (or none): start over.
        this.videoPid = video;
        this.videoCodec = codec;
        this.held = null;
        this.frame = [];
        this.frameBytes = 0;
        this.repeating = null;
      }
      return;
    }
    if (pid !== this.videoPid) return;
    let body = payload;
    if (unitStart) {
      // A new frame: its PES header carries the PTS; hash only the frame's own data.
      this.held ??= [];
      this.frameRandomAccess = randomAccess;
      this.framePts = null;
      if (p[payload] === 0 && p[payload + 1] === 0 && p[payload + 2] === 1 && payload + 9 <= PACKET) {
        if (p[payload + 7] & 0x80 && payload + 14 <= PACKET) this.framePts = readPts(p, payload + 9);
        body = payload + 9 + p[payload + 8];
      }
    }
    if (body >= PACKET || this.frameBytes > MAX_FRAME_BYTES) return;
    const part = p.subarray(body);
    this.frame.push(part);
    this.frameBytes += part.length;
  }
}

function readPts(p: Buffer, at: number): number {
  return (p[at] & 0x0e) * 2 ** 29 + (p[at + 1] << 22) + ((p[at + 2] & 0xfe) << 14) + (p[at + 3] << 7) + (p[at + 4] >> 1);
}

/** b − a in 90 kHz units, across the 33-bit wrap. */
function ptsDiff(a: number, b: number): number {
  let d = (b - a + 2 ** 33) % 2 ** 33;
  if (d > 2 ** 32) d -= 2 ** 33;
  return d;
}

const timeStep = (from: number, to: number) => {
  const s = ptsDiff(from, to) / 90_000;
  return `${s < 0 ? "went back" : "moved on"} ${Math.abs(s).toFixed(1)} s`;
};

/** Whether a video frame's data holds a keyframe: an MPEG-2 I-picture, H.264 IDR slice or HEVC IRAP picture. */
function isKeyframe(data: Buffer, codec: VideoCodec | null): boolean {
  for (let i = 0; i + 4 < data.length; i++) {
    if (data[i] !== 0 || data[i + 1] !== 0 || data[i + 2] !== 1) continue;
    const b = data[i + 3];
    if (codec === "h264") {
      const type = b & 0x1f;
      if (type === 5) return true;
      if (type === 1) return false;
    } else if (codec === "hevc") {
      const type = (b >> 1) & 0x3f;
      if (type >= 16 && type <= 21) return true;
      if (type < 16) return false;
    } else if (codec === "mpeg2" && b === 0x00 && i + 5 < data.length) {
      // Picture start code: picture_coding_type 1 is an I-picture.
      return ((data[i + 5] >> 3) & 0x7) === 1;
    }
  }
  return false;
}
