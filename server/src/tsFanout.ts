import { randomUUID } from "node:crypto";
import type { Response } from "express";

/**
 * Shares one live MPEG-TS stream (ffmpeg's stdout) with any number of HTTP clients (spec: Live TV, `streamUrl`).
 *
 * **Real-time pace.** Providers send a stream faster than real time for minutes after connecting (from a buffer
 * of the past, until they reach the live edge). HLS players skip to the newest segments, but a player of a
 * continuous stream plays everything at 1×: it would fall further behind, fill its buffer, stop reading and be
 * disconnected as stalled. So the stream is passed on at the pace of its own clock (PCR), a few seconds ahead
 * (PACE_LEAD_MS) as the players' buffer, and the surplus waits here.
 *
 * **Joining.** A player can start decoding only at a keyframe, so the stream sent since the latest video keyframe
 * is kept: a client joining gets the latest PAT and PMT, then that, then the live data, and starts at once.
 * ffmpeg's mpegts muxer marks keyframes with the random access indicator. A stream without video is cut at its
 * PAT instead (ffmpeg repeats it every 0.1 s).
 *
 * **Resuming.** Each response tells where it starts in the stream: `X-Stream-Id` (this stream; a new one after a
 * restart) and `X-Stream-Time` (ms on the stream's clock, which runs without jumps, of the first data sent). The
 * last RESUME_HISTORY_MS sent are kept, so a player that reconnects can ask for the point it stopped at and get the
 * stream from the keyframe before it: it continues there, neither showing frames again nor missing any (spec CHD-13).
 * It then stays that far behind the live stream.
 *
 * Clients never slow the stream down: ffmpeg writes the HLS renditions too, so stdout is always read, and a client
 * that falls too far behind is disconnected.
 */

const PACKET = 188;
const SYNC = 0x47;
/** How far ahead of real time the stream is sent: what players have buffered against network hiccups. */
const PACE_LEAD_MS = 3_000;
/** How often due data is sent. */
const PACE_TICK_MS = 20;
/** A clock jump bigger than this (a provider restart, a splice) is a discontinuity, not time passing. */
const MAX_CLOCK_STEP_MS = 10_000;
/**
 * Most surplus kept waiting. Past it, the waiting stream is skipped to its newest keyframe and the clients
 * reconnect to it (they would otherwise see a jump in time).
 */
const MAX_WAITING_BYTES = 256 * 1024 * 1024;
/** The kept stream is dropped past this (a channel with very rare keyframes); clients then join at the next one. */
const MAX_CACHE_BYTES = 16 * 1024 * 1024;
/** How much of the sent stream is kept for reconnecting players (RESUME_HISTORY_MAX_BYTES at most). */
const RESUME_HISTORY_MS = 30_000;
const RESUME_HISTORY_MAX_BYTES = 64 * 1024 * 1024;
/** A client with this much unsent data has stalled: disconnect it. */
const MAX_CLIENT_BACKLOG = 8 * 1024 * 1024;
/** PMT stream types of video (MPEG-1/2, MPEG-4, H.264, HEVC, CAVS, VC-1). */
const VIDEO_TYPES = new Set([0x01, 0x02, 0x10, 0x1b, 0x24, 0x42, 0xea]);
const PCR_WRAP = 2 ** 33;

/** A sent group, kept for reconnecting players. */
interface Sent {
  data: Buffer;
  streamMs: number;
  /** Byte offset in `data` of the last point a player can start at, or -1. */
  cutAt: number;
}

interface Client {
  res: Response;
  onData: () => void;
}

/** Consecutive packets sent together: those from one PCR to the next. */
interface Group {
  packets: Buffer[];
  bytes: number;
  /** Stream time (ms on the stream's clock, without jumps) at the group's PCR. */
  streamMs: number;
  /** Index in `packets` of the last packet a player can start at, or -1. */
  cut: number;
}

export class TsFanout {
  private clients = new Set<Client>();
  private leftover: Buffer | null = null;
  private pmtPid: number | null = null;
  private pcrPid: number | null = null;
  /** Null until the PMT is read; -1 for a stream without video. */
  private videoPid: number | null = null;
  private pat: Buffer | null = null;
  private pmt: Buffer | null = null;

  /** Stream waiting for its time; the last group is still growing. */
  private waiting: Group[] = [];
  private waitingBytes = 0;
  /** The stream clock: last PCR (90 kHz) and the time it maps to. */
  private lastPcr: number | null = null;
  private streamMs = 0;
  /** Wall-clock time (Date.now()) at which stream time 0 is due; set at the first PCR. */
  private startWall: number | null = null;
  private timer: NodeJS.Timeout | null = null;

  /** The stream sent since the latest keyframe (since the start until the first one), or null when over the cap. */
  private cache: Buffer[] | null = [];
  private cacheBytes = 0;
  /** Stream time of the cache's first data. */
  private cacheStartMs = 0;
  /** Sent as `X-Stream-Id`: tells this stream from the next one, whose clock starts again. */
  readonly id = randomUUID();
  /** The stream sent in the last RESUME_HISTORY_MS, oldest first. */
  private history: Sent[] = [];
  private historyBytes = 0;
  private ended = false;
  /** When the first keyframe was sent (Date.now()), or null. */
  firstKeyframeAt: number | null = null;

  /** Takes ffmpeg's output, in chunks of any size. */
  push(chunk: Buffer): void {
    if (this.ended) return;
    let data = this.leftover ? Buffer.concat([this.leftover, chunk]) : chunk;
    // ffmpeg writes whole packets; resynchronise only if that ever isn't so.
    let start = 0;
    while (start < data.length && data[start] !== SYNC) start++;
    const usable = data.length - start - ((data.length - start) % PACKET);
    this.leftover = usable < data.length - start ? Buffer.from(data.subarray(start + usable)) : null;
    data = data.subarray(start, start + usable);

    for (let off = 0; off < data.length; off += PACKET) {
      const packet = data.subarray(off, off + PACKET);
      if (packet[0] !== SYNC) continue;
      const { cut, pcr } = this.inspect(packet);
      if (pcr !== null || this.waiting.length === 0) this.startGroup(pcr);
      const group = this.waiting[this.waiting.length - 1];
      if (cut) group.cut = group.packets.length;
      group.packets.push(packet);
      group.bytes += PACKET;
      this.waitingBytes += PACKET;
    }
    if (this.waitingBytes > MAX_WAITING_BYTES) this.skipAhead();
    this.release();
    if (!this.timer && !this.ended) this.timer = setInterval(() => this.release(), PACE_TICK_MS);
  }

  /** Whether a player can start from the stream now: its first keyframe (or, without video, the PMT) was sent. */
  get playable(): boolean {
    return this.firstKeyframeAt !== null;
  }

  /**
   * Sends the stream to `res` until it ends or the client goes; `onData` runs whenever data is sent. With `resume`
   * (a point of this stream), it starts at the last keyframe at or before it, if that was kept; otherwise at the
   * latest keyframe.
   */
  subscribe(res: Response, onData: () => void, resume?: { id: string; ms: number }): void {
    res.status(200);
    res.setHeader("Content-Type", "video/mp2t");
    res.setHeader("Cache-Control", "no-cache, no-store");
    const from = resume?.id === this.id ? this.resumePoint(resume.ms) : -1;
    // Where this response starts on the stream's clock: the kept keyframe, the cache, or the next data to be sent.
    const startMs =
      from >= 0 ? this.history[from].streamMs : this.cache?.length ? this.cacheStartMs : (this.waiting[0]?.streamMs ?? this.streamMs);
    res.setHeader("X-Stream-Id", this.id);
    res.setHeader("X-Stream-Time", String(Math.round(startMs)));
    if (this.ended) {
      res.end();
      return;
    }
    res.flushHeaders();
    const client: Client = { res, onData };
    this.clients.add(client);
    res.on("close", () => this.clients.delete(client));
    // A cache that starts at a keyframe already follows a PAT and PMT; send them again so the player has them first.
    const kept =
      from >= 0
        ? [this.history[from].data.subarray(this.history[from].cutAt), ...this.history.slice(from + 1).map((s) => s.data)]
        : (this.cache ?? []);
    const head = [this.pat, this.pmt, ...kept].filter((b): b is Buffer => b !== null);
    if (head.length > 0) this.send(client, Buffer.concat(head));
  }

  /** The stream has stopped: end every client's response. */
  end(): void {
    if (this.ended) return;
    this.ended = true;
    if (this.timer) clearInterval(this.timer);
    this.timer = null;
    this.waiting = [];
    this.cache = null;
    this.history = [];
    this.historyBytes = 0;
    this.disconnectAll();
  }

  /** Index in `history` of the last group with a keyframe at or before `ms`, or -1. */
  private resumePoint(ms: number): number {
    for (let i = this.history.length - 1; i >= 0; i--) {
      if (this.history[i].cutAt >= 0 && this.history[i].streamMs <= ms) return i;
    }
    return -1;
  }

  /** Starts the next group, at a PCR (null: before the first one). Advances the stream clock. */
  private startGroup(pcr: number | null): void {
    if (pcr !== null) {
      if (this.lastPcr !== null) {
        let step = (pcr - this.lastPcr + PCR_WRAP) % PCR_WRAP;
        if (step > PCR_WRAP / 2) step -= PCR_WRAP;
        const stepMs = step / 90;
        // A jump counts as no time: the stream simply continues from there.
        if (stepMs > 0 && stepMs <= MAX_CLOCK_STEP_MS) this.streamMs += stepMs;
      }
      this.lastPcr = pcr;
      // Everything up to the first PCR is due at once.
      this.startWall ??= Date.now();
    }
    this.waiting.push({ packets: [], bytes: 0, streamMs: this.streamMs, cut: -1 });
  }

  /** Sends every group that is due, except the one still growing. */
  private release(): void {
    if (this.startWall === null) return;
    const dueBefore = Date.now() - this.startWall + PACE_LEAD_MS;
    while (this.waiting.length > 1 && this.waiting[0].streamMs <= dueBefore) {
      const group = this.waiting.shift()!;
      this.waitingBytes -= group.bytes;
      this.sendGroup(group);
    }
  }

  private sendGroup(group: Group): void {
    const { packets } = group;
    if (group.cut >= 0) {
      if (this.firstKeyframeAt === null) this.firstKeyframeAt = Date.now();
      this.cache = [Buffer.concat(packets.slice(group.cut))];
      this.cacheBytes = this.cache[0].length;
      this.cacheStartMs = group.streamMs;
    }
    const data = Buffer.concat(packets);
    this.history.push({ data, streamMs: group.streamMs, cutAt: group.cut * PACKET });
    this.historyBytes += data.length;
    while (
      this.history.length > 1 &&
      (this.history[0].streamMs < group.streamMs - RESUME_HISTORY_MS || this.historyBytes > RESUME_HISTORY_MAX_BYTES)
    ) {
      this.historyBytes -= this.history.shift()!.data.length;
    }
    if (group.cut < 0 && this.cache) {
      this.cache.push(data);
      this.cacheBytes += data.length;
      if (this.cacheBytes > MAX_CACHE_BYTES) {
        this.cache = null;
        this.cacheBytes = 0;
      }
    }
    for (const client of this.clients) this.send(client, data);
  }

  /**
   * The provider is further ahead than can be kept: drop the waiting stream up to its newest keyframe, which
   * becomes due now. The clients reconnect (their players see the stream end, ask why and are told nothing is
   * wrong), and so start cleanly from there instead of seeing time jump.
   */
  private skipAhead(): void {
    let at = -1;
    for (let i = this.waiting.length - 2; i >= 0 && at < 0; i--) if (this.waiting[i].cut >= 0) at = i;
    if (at < 0) return;
    console.warn(`[live] the provider is ${Math.round((this.waitingBytes / 1024 / 1024))} MB ahead of real time; skipping to the latest keyframe`);
    const dropped = this.waiting.splice(0, at);
    for (const g of dropped) this.waitingBytes -= g.bytes;
    const first = this.waiting[0];
    this.waitingBytes -= first.cut * PACKET;
    first.bytes -= first.cut * PACKET;
    first.packets = first.packets.slice(first.cut);
    first.cut = 0;
    this.startWall = Date.now() - first.streamMs;
    this.cache = [];
    this.cacheBytes = 0;
    // The kept stream is before the jump: players start again from the new keyframe.
    this.history = [];
    this.historyBytes = 0;
    this.disconnectAll();
  }

  private disconnectAll(): void {
    for (const { res } of this.clients) res.end();
    this.clients.clear();
  }

  private send(client: Client, data: Buffer): void {
    const { res } = client;
    if (res.writableLength > MAX_CLIENT_BACKLOG) {
      this.clients.delete(client);
      res.destroy();
      return;
    }
    res.write(data);
    client.onData();
  }

  /**
   * Reads the PAT and PMT and keeps their latest packets. `cut`: the packet starts a point a player can start at;
   * `pcr`: the packet's program clock reference (90 kHz), if it carries one.
   */
  private inspect(p: Buffer): { cut: boolean; pcr: number | null } {
    const pid = ((p[1] & 0x1f) << 8) | p[2];
    const unitStart = (p[1] & 0x40) !== 0;
    const adaptation = (p[3] >> 4) & 0x3;
    let payload = 4;
    let randomAccess = false;
    let pcr: number | null = null;
    if (adaptation & 0x2) {
      const length = p[4];
      if (length > 0) {
        randomAccess = (p[5] & 0x40) !== 0;
        if (p[5] & 0x10 && length >= 7 && pid === this.pcrPid) {
          pcr = p[6] * 2 ** 25 + p[7] * 2 ** 17 + p[8] * 2 ** 9 + p[9] * 2 + (p[10] >> 7);
        }
      }
      payload = 5 + length;
    }
    if (!(adaptation & 0x1) || payload >= PACKET) return { cut: false, pcr };

    if (pid === 0 && unitStart) {
      this.pat = Buffer.from(p);
      const table = payload + 1 + p[payload];
      if (p[table] === 0x00) {
        const end = Math.min(table + 3 + (((p[table + 1] & 0x0f) << 8) | p[table + 2]) - 4, PACKET);
        for (let i = table + 8; i + 4 <= end; i += 4) {
          const program = (p[i] << 8) | p[i + 1];
          if (program !== 0) {
            this.pmtPid = ((p[i + 2] & 0x1f) << 8) | p[i + 3];
            break;
          }
        }
      }
      return { cut: this.videoPid === -1, pcr };
    }
    if (pid === this.pmtPid && unitStart) {
      this.pmt = Buffer.from(p);
      const table = payload + 1 + p[payload];
      if (p[table] === 0x02) {
        const end = Math.min(table + 3 + (((p[table + 1] & 0x0f) << 8) | p[table + 2]) - 4, PACKET);
        this.pcrPid = ((p[table + 8] & 0x1f) << 8) | p[table + 9];
        let i = table + 12 + (((p[table + 10] & 0x0f) << 8) | p[table + 11]);
        let video = -1;
        while (i + 5 <= end) {
          const pidOf = ((p[i + 1] & 0x1f) << 8) | p[i + 2];
          if (VIDEO_TYPES.has(p[i]) && video === -1) video = pidOf;
          i += 5 + (((p[i + 3] & 0x0f) << 8) | p[i + 4]);
        }
        this.videoPid = video;
      }
      return { cut: false, pcr };
    }
    return { cut: pid === this.videoPid && unitStart && randomAccess, pcr };
  }
}
