/**
 * Just enough MPEG-TS demuxing to find DVB subtitle streams (EN 300 468 subtitling descriptor) and collect their
 * PES packets. hls.js demuxes the audio and video itself but drops private-data streams like these.
 */

const PACKET = 188;
const SYNC = 0x47;

export interface DvbSubStream {
  pid: number;
  /**
   * ISO 639-2 code, lower case, as the server lists it: null when the stream gives none or several (ffmpeg then
   * reports "fin,swe", which the server doesn't take as a language).
   */
  language: string | null;
  compositionPageId: number;
  ancillaryPageId: number;
}

export interface SubtitlePes {
  pid: number;
  /** 33-bit presentation timestamp in 90 kHz units. */
  pts: number;
  data: Uint8Array;
}

/** Keeps the program tables across segments (a segment may lack them) and gathers PES packets per push. */
export class TsDemuxer {
  private pmtPid = -1;
  /** DVB subtitle streams in program order. */
  streams: DvbSubStream[] = [];
  private partial = new Map<number, Uint8Array[]>();

  /**
   * Demuxes one whole segment. A PES cut off at the end (possible in byte-range segments of a recording) is kept
   * for the next push when that `continues` this segment, and dropped otherwise.
   */
  push(bytes: Uint8Array, continues: boolean): SubtitlePes[] {
    const out: SubtitlePes[] = [];
    if (!continues) this.partial.clear();
    // Segments normally start on a packet; otherwise find two sync bytes a packet apart.
    let start = 0;
    while (start < PACKET && start + PACKET < bytes.length && !(bytes[start] === SYNC && bytes[start + PACKET] === SYNC)) start++;
    for (let p = start; p + PACKET <= bytes.length; p += PACKET) {
      if (bytes[p] !== SYNC) continue;
      const pusi = (bytes[p + 1] & 0x40) !== 0;
      const pid = ((bytes[p + 1] & 0x1f) << 8) | bytes[p + 2];
      const afc = (bytes[p + 3] >> 4) & 3;
      if (!(afc & 1)) continue; // no payload
      let off = p + 4;
      if (afc === 3) off += 1 + bytes[p + 4];
      if (off >= p + PACKET) continue;
      const payload = bytes.subarray(off, p + PACKET);
      if (pid === 0) {
        if (pusi) this.parsePat(payload);
      } else if (pid === this.pmtPid) {
        if (pusi) this.parsePmt(payload);
      } else if (this.streams.some((s) => s.pid === pid)) {
        if (pusi) this.flush(pid, out);
        if (pusi || this.partial.has(pid)) {
          const parts = this.partial.get(pid) ?? [];
          parts.push(payload);
          this.partial.set(pid, parts);
        }
      }
    }
    for (const [pid, parts] of [...this.partial]) {
      const declared = parts[0].length >= 6 ? (parts[0][4] << 8) | parts[0][5] : 0;
      const have = parts.reduce((n, part) => n + part.length, 0);
      if (!declared || have >= 6 + declared) this.flush(pid, out);
      else this.partial.set(pid, parts.map((part) => part.slice())); // the segment buffer goes away
    }
    return out;
  }

  private flush(pid: number, out: SubtitlePes[]) {
    const parts = this.partial.get(pid);
    this.partial.delete(pid);
    if (!parts) return;
    const pes = concat(parts);
    // packet_start_code_prefix, then stream_id, PES_packet_length and the optional header.
    if (pes.length < 9 || pes[0] !== 0 || pes[1] !== 0 || pes[2] !== 1) return;
    const declared = (pes[4] << 8) | pes[5];
    const flags = pes[7];
    const headerLength = pes[8];
    if (!(flags & 0x80) || pes.length < 14) return; // no PTS: can't time it
    const pts =
      (pes[9] & 0x0e) * 536870912 + // << 29, kept in float range
      ((pes[10] << 22) | ((pes[11] & 0xfe) << 14) | (pes[12] << 7) | (pes[13] >> 1));
    const end = declared ? Math.min(pes.length, 6 + declared) : pes.length;
    const dataStart = 9 + headerLength;
    if (dataStart >= end) return;
    out.push({ pid, pts, data: pes.subarray(dataStart, end) });
  }

  private parsePat(payload: Uint8Array) {
    const s = section(payload);
    if (!s || s[0] !== 0x00) return;
    const length = ((s[1] & 0x0f) << 8) | s[2];
    for (let i = 8; i + 4 <= 3 + length - 4; i += 4) {
      const program = (s[i] << 8) | s[i + 1];
      if (program === 0) continue; // network PID
      this.pmtPid = ((s[i + 2] & 0x1f) << 8) | s[i + 3];
      return;
    }
  }

  private parsePmt(payload: Uint8Array) {
    const s = section(payload);
    if (!s || s[0] !== 0x02) return;
    const end = Math.min(s.length, 3 + (((s[1] & 0x0f) << 8) | s[2]) - 4);
    const programInfoLength = ((s[10] & 0x0f) << 8) | s[11];
    const streams: DvbSubStream[] = [];
    for (let i = 12 + programInfoLength; i + 5 <= end; ) {
      const type = s[i];
      const pid = ((s[i + 1] & 0x1f) << 8) | s[i + 2];
      const esInfoLength = ((s[i + 3] & 0x0f) << 8) | s[i + 4];
      const descEnd = Math.min(end, i + 5 + esInfoLength);
      if (type === 0x06) {
        for (let d = i + 5; d + 2 <= descEnd; d += 2 + s[d + 1]) {
          if (s[d] !== 0x59) continue;
          const entries: { language: string; composition: number; ancillary: number }[] = [];
          for (let e = d + 2; e + 8 <= Math.min(descEnd, d + 2 + s[d + 1]); e += 8) {
            entries.push({
              language: String.fromCharCode(s[e], s[e + 1], s[e + 2]),
              composition: (s[e + 4] << 8) | s[e + 5],
              ancillary: (s[e + 6] << 8) | s[e + 7],
            });
          }
          if (!entries.length) break;
          const lang = entries.length === 1 && /^[a-z]{2,3}$/i.test(entries[0].language.trim()) ? entries[0].language.trim().toLowerCase() : null;
          streams.push({ pid, language: lang, compositionPageId: entries[0].composition, ancillaryPageId: entries[0].ancillary });
          break;
        }
      }
      i = descEnd;
    }
    this.streams = streams;
  }
}

/** The PSI section that starts in this payload (after the pointer field); whole sections fit one packet here. */
function section(payload: Uint8Array): Uint8Array | null {
  const start = 1 + payload[0];
  if (start + 12 > payload.length) return null;
  return payload.subarray(start);
}

/** Always copies: the segment's buffer is handed on to hls.js's worker (and detached) after demuxing. */
function concat(parts: Uint8Array[]): Uint8Array {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let o = 0;
  for (const p of parts) {
    out.set(p, o);
    o += p.length;
  }
  return out;
}
