/**
 * DVB subtitle decoder (ETSI EN 300 743), modelled on FFmpeg's libavcodec/dvbsubdec.c. It turns the PES payloads
 * of one subtitle stream into display sets: the bitmaps of the page's regions and where they go on screen.
 */

export interface DisplayRegion {
  x: number;
  y: number;
  image: ImageData;
}

export interface DisplaySet {
  /** 90 kHz presentation timestamp of the PES that completed it. */
  pts: number;
  /** Seconds the page may stay on screen at most (page_time_out). */
  timeout: number;
  /** The display the region positions refer to (720×576 unless the stream says otherwise). */
  width: number;
  height: number;
  /** Empty: clear the screen. */
  regions: DisplayRegion[];
}

interface Clut {
  c2: Uint32Array;
  c4: Uint32Array;
  c8: Uint32Array;
}

interface Region {
  width: number;
  height: number;
  /** Bits per pixel: 2, 4 or 8. */
  depth: number;
  clutId: number;
  pixels: Uint8Array;
  objects: { id: number; x: number; y: number }[];
}

/** Packs a colour for a Uint32Array view of ImageData (little-endian RGBA). */
const rgba = (r: number, g: number, b: number, a: number) => ((a << 24) | (b << 16) | (g << 8) | r) >>> 0;
const clamp = (v: number) => (v < 0 ? 0 : v > 255 ? 255 : Math.round(v));

/** The default CLUTs of EN 300 743 section 10 (as FFmpeg builds them). */
const DEFAULT_CLUT: Clut = (() => {
  const c2 = new Uint32Array([rgba(0, 0, 0, 0), rgba(255, 255, 255, 255), rgba(0, 0, 0, 255), rgba(127, 127, 127, 255)]);
  const c4 = new Uint32Array(16);
  for (let i = 1; i < 16; i++) {
    const v = i < 8 ? 255 : 127;
    c4[i] = rgba(i & 1 ? v : 0, i & 2 ? v : 0, i & 4 ? v : 0, 255);
  }
  const c8 = new Uint32Array(256);
  for (let i = 1; i < 256; i++) {
    if (i < 8) {
      c8[i] = rgba(i & 1 ? 255 : 0, i & 2 ? 255 : 0, i & 4 ? 255 : 0, 63);
      continue;
    }
    const level = (lo: number, hi: number, a: number, b: number) => (i & lo ? a : 0) + (i & hi ? b : 0);
    switch (i & 0x88) {
      case 0x00:
        c8[i] = rgba(level(1, 0x10, 85, 170), level(2, 0x20, 85, 170), level(4, 0x40, 85, 170), 255);
        break;
      case 0x08:
        c8[i] = rgba(level(1, 0x10, 85, 170), level(2, 0x20, 85, 170), level(4, 0x40, 85, 170), 127);
        break;
      case 0x80:
        c8[i] = rgba(127 + level(1, 0x10, 43, 85), 127 + level(2, 0x20, 43, 85), 127 + level(4, 0x40, 43, 85), 255);
        break;
      default:
        c8[i] = rgba(level(1, 0x10, 43, 85), level(2, 0x20, 43, 85), level(4, 0x40, 43, 85), 255);
    }
  }
  return { c2, c4, c8 };
})();

const DEFAULT_MAP_2_TO_4 = [0x0, 0x7, 0x8, 0xf];
const DEFAULT_MAP_2_TO_8 = [0x00, 0x77, 0x88, 0xff];
const DEFAULT_MAP_4_TO_8 = Array.from({ length: 16 }, (_, i) => i * 0x11);

class Bits {
  private bit = 0;
  constructor(
    private data: Uint8Array,
    private pos: number,
  ) {}
  get(n: number): number {
    let v = 0;
    for (let i = 0; i < n; i++) {
      const byte = this.data[this.pos] ?? 0;
      v = (v << 1) | ((byte >> (7 - this.bit)) & 1);
      if (++this.bit === 8) {
        this.bit = 0;
        this.pos++;
      }
    }
    return v;
  }
  /** The byte position after aligning to the next byte. */
  aligned(): number {
    return this.bit ? this.pos + 1 : this.pos;
  }
  done(): boolean {
    return this.pos >= this.data.length;
  }
}

const u16 = (b: Uint8Array, i: number) => (b[i] << 8) | b[i + 1];

export class DvbSubDecoder {
  private regions = new Map<number, Region>();
  private cluts = new Map<number, Clut>();
  private page: { id: number; x: number; y: number }[] = [];
  private pageTimeout = 0;
  /** A page composition arrived that hasn't been shown yet. */
  private pending = false;
  private display = { width: 720, height: 576, x: 0, y: 0 };

  constructor(
    private compositionPageId: number,
    private ancillaryPageId: number,
  ) {}

  /** Forgets everything, e.g. after a seek: the next acquisition point rebuilds the page. */
  reset() {
    this.regions.clear();
    this.cluts.clear();
    this.page = [];
    this.pending = false;
    this.display = { width: 720, height: 576, x: 0, y: 0 };
  }

  /** Decodes one PES payload (data_identifier 0x20 onwards). */
  decode(data: Uint8Array, pts: number): DisplaySet[] {
    const out: DisplaySet[] = [];
    if (data.length < 3 || data[0] !== 0x20 || data[1] !== 0x00) return out;
    let i = 2;
    // Some providers' packets have the header more than once, one per ffmpeg copy on the way (spec CHD-15).
    while (data[i] === 0x20 && data[i + 1] === 0x00) i += 2;
    while (i + 6 <= data.length && data[i] === 0x0f) {
      const type = data[i + 1];
      const pageId = u16(data, i + 2);
      const length = u16(data, i + 4);
      const seg = data.subarray(i + 6, Math.min(data.length, i + 6 + length));
      i += 6 + length;
      if (pageId !== this.compositionPageId && pageId !== this.ancillaryPageId) continue;
      try {
        switch (type) {
          case 0x10:
            this.pageComposition(seg);
            break;
          case 0x11:
            this.regionComposition(seg);
            break;
          case 0x12:
            this.clutDefinition(seg);
            break;
          case 0x13:
            this.objectData(seg);
            break;
          case 0x14:
            this.displayDefinition(seg);
            break;
          case 0x80:
            out.push(this.displaySet(pts));
            break;
        }
      } catch {
        // A damaged segment: skip it rather than lose the stream.
      }
    }
    // Some broadcasters leave out the end of display set segment.
    if (this.pending) out.push(this.displaySet(pts));
    return out;
  }

  private pageComposition(b: Uint8Array) {
    if (b.length < 2) return;
    this.pageTimeout = b[0];
    const state = (b[1] >> 2) & 3;
    // Acquisition point or mode change: a complete page follows, so start over.
    if (state === 1 || state === 2) {
      this.regions.clear();
      this.cluts.clear();
    }
    this.page = [];
    for (let i = 2; i + 6 <= b.length; i += 6) {
      this.page.push({ id: b[i], x: u16(b, i + 2), y: u16(b, i + 4) });
    }
    this.pending = true;
  }

  private regionComposition(b: Uint8Array) {
    if (b.length < 10) return;
    const id = b[0];
    const fill = (b[1] & 0x08) !== 0;
    const width = u16(b, 2);
    const height = u16(b, 4);
    const depth = 1 << ((b[6] >> 2) & 7);
    if (width === 0 || height === 0 || ![2, 4, 8].includes(depth)) return;
    const clutId = b[7];
    const background = depth === 8 ? b[8] : depth === 4 ? b[9] >> 4 : (b[9] >> 2) & 3;
    let region = this.regions.get(id);
    if (!region || region.width !== width || region.height !== height || region.depth !== depth) {
      region = { width, height, depth, clutId, pixels: new Uint8Array(width * height).fill(background), objects: [] };
      this.regions.set(id, region);
    } else if (fill) {
      region.pixels.fill(background);
    }
    region.clutId = clutId;
    region.objects = [];
    for (let i = 10; i + 6 <= b.length; ) {
      const objectType = b[i + 2] >> 6;
      region.objects.push({ id: u16(b, i), x: u16(b, i + 2) & 0xfff, y: u16(b, i + 4) & 0xfff });
      i += objectType === 1 || objectType === 2 ? 8 : 6;
    }
  }

  private clutDefinition(b: Uint8Array) {
    if (b.length < 2) return;
    const id = b[0];
    let clut = this.cluts.get(id);
    if (!clut) {
      clut = { c2: DEFAULT_CLUT.c2.slice(), c4: DEFAULT_CLUT.c4.slice(), c8: DEFAULT_CLUT.c8.slice() };
      this.cluts.set(id, clut);
    }
    for (let i = 2; i + 2 <= b.length; ) {
      const entry = b[i];
      const flags = b[i + 1];
      i += 2;
      let y: number, cr: number, cb: number, t: number;
      if (flags & 1) {
        if (i + 4 > b.length) break;
        [y, cr, cb, t] = [b[i], b[i + 1], b[i + 2], b[i + 3]];
        i += 4;
      } else {
        if (i + 2 > b.length) break;
        y = b[i] & 0xfc;
        cr = (((b[i] & 3) << 2) | ((b[i + 1] >> 6) & 3)) << 4;
        cb = (b[i + 1] << 2) & 0xf0;
        t = (b[i + 1] << 6) & 0xc0;
        i += 2;
      }
      let color: number;
      if (y === 0) {
        color = rgba(0, 0, 0, 0); // Y = 0 means fully transparent
      } else {
        // ITU-R BT.601, studio range
        const yy = 1.164 * (y - 16);
        color = rgba(
          clamp(yy + 1.596 * (cr - 128)),
          clamp(yy - 0.813 * (cr - 128) - 0.391 * (cb - 128)),
          clamp(yy + 2.018 * (cb - 128)),
          255 - t,
        );
      }
      if (flags & 0x80 && entry < 4) clut.c2[entry] = color;
      if (flags & 0x40 && entry < 16) clut.c4[entry] = color;
      if (flags & 0x20) clut.c8[entry] = color;
    }
  }

  private objectData(b: Uint8Array) {
    if (b.length < 3) return;
    const id = u16(b, 0);
    const codingMethod = (b[2] >> 2) & 3;
    const nonModifying = (b[2] & 0x02) !== 0;
    if (codingMethod !== 0 || b.length < 7) return; // character-coded objects aren't used in practice
    const topLength = u16(b, 3);
    const bottomLength = u16(b, 5);
    const top = b.subarray(7, 7 + topLength);
    const bottom = bottomLength ? b.subarray(7 + topLength, 7 + topLength + bottomLength) : top;
    for (const region of this.regions.values()) {
      for (const o of region.objects) {
        if (o.id !== id) continue;
        this.drawField(region, top, o.x, o.y, nonModifying);
        this.drawField(region, bottom, o.x, o.y + 1, nonModifying);
      }
    }
  }

  /** Decodes one field's pixel-data sub-blocks into every other line of the region, starting at (x0, y0). */
  private drawField(region: Region, data: Uint8Array, x0: number, y0: number, nonModifying: boolean) {
    let map24 = DEFAULT_MAP_2_TO_4;
    let map28 = DEFAULT_MAP_2_TO_8;
    let map48 = DEFAULT_MAP_4_TO_8;
    let x = x0;
    let y = y0;
    const put = (code: number, run: number, map: number[] | null) => {
      if (nonModifying && code === 1) {
        x += run;
        return;
      }
      const value = map ? map[code] : code;
      if (y < region.height) {
        const row = y * region.width;
        const end = Math.min(region.width, x + run);
        for (let px = Math.max(0, x); px < end; px++) region.pixels[row + px] = value;
      }
      x += run;
    };
    let pos = 0;
    while (pos < data.length) {
      const type = data[pos++];
      switch (type) {
        case 0x10: {
          const map = region.depth === 4 ? map24 : region.depth === 8 ? map28 : null;
          pos = read2bit(data, pos, (c, r) => put(c, r, map));
          break;
        }
        case 0x11: {
          if (region.depth < 4) return;
          const map = region.depth === 8 ? map48 : null;
          pos = read4bit(data, pos, (c, r) => put(c, r, map));
          break;
        }
        case 0x12:
          if (region.depth < 8) return;
          pos = read8bit(data, pos, (c, r) => put(c, r, null));
          break;
        case 0x20:
          map24 = [data[pos] >> 4, data[pos] & 15, data[pos + 1] >> 4, data[pos + 1] & 15];
          pos += 2;
          break;
        case 0x21:
          map28 = [data[pos], data[pos + 1], data[pos + 2], data[pos + 3]];
          pos += 4;
          break;
        case 0x22:
          map48 = Array.from(data.subarray(pos, pos + 16));
          pos += 16;
          break;
        case 0xf0: // end of object line
          x = x0;
          y += 2;
          break;
        default:
          return;
      }
    }
  }

  private displayDefinition(b: Uint8Array) {
    if (b.length < 5) return;
    const window = (b[0] & 0x08) !== 0;
    this.display = { width: u16(b, 1) + 1, height: u16(b, 3) + 1, x: 0, y: 0 };
    if (window && b.length >= 13) {
      this.display.x = u16(b, 5);
      this.display.y = u16(b, 9);
    }
  }

  private displaySet(pts: number): DisplaySet {
    this.pending = false;
    const regions: DisplayRegion[] = [];
    for (const p of this.page) {
      const region = this.regions.get(p.id);
      if (!region) continue;
      const clut = this.cluts.get(region.clutId) ?? DEFAULT_CLUT;
      const palette = region.depth === 8 ? clut.c8 : region.depth === 4 ? clut.c4 : clut.c2;
      const image = new ImageData(region.width, region.height);
      const out = new Uint32Array(image.data.buffer);
      let visible = false;
      for (let i = 0; i < region.pixels.length; i++) {
        const c = palette[region.pixels[i]];
        out[i] = c;
        if (c >>> 24) visible = true;
      }
      if (visible) regions.push({ x: this.display.x + p.x, y: this.display.y + p.y, image });
    }
    return { pts, timeout: this.pageTimeout, width: this.display.width, height: this.display.height, regions };
  }
}

type Emit = (code: number, run: number) => void;

function read2bit(data: Uint8Array, pos: number, emit: Emit): number {
  const bits = new Bits(data, pos);
  while (!bits.done()) {
    // Each switch bit is read only when the one before it was 0 (EN 300 743, 2-bit/pixel code string).
    const code = bits.get(2);
    if (code) {
      emit(code, 1);
      continue;
    }
    if (bits.get(1)) {
      const run = bits.get(3) + 3;
      emit(bits.get(2), run);
      continue;
    }
    if (bits.get(1)) {
      emit(0, 1);
    } else {
      const s = bits.get(2);
      if (s === 0) break; // end of string
      if (s === 1) emit(0, 2);
      else if (s === 2) {
        const run = bits.get(4) + 12;
        emit(bits.get(2), run);
      } else {
        const run = bits.get(8) + 29;
        emit(bits.get(2), run);
      }
    }
  }
  return bits.aligned();
}

function read4bit(data: Uint8Array, pos: number, emit: Emit): number {
  const bits = new Bits(data, pos);
  while (!bits.done()) {
    // Each switch bit is read only when the one before it was 1 (EN 300 743, 4-bit/pixel code string).
    const code = bits.get(4);
    if (code) {
      emit(code, 1);
      continue;
    }
    if (!bits.get(1)) {
      const run = bits.get(3);
      if (run === 0) break; // end of string
      emit(0, run + 2);
      continue;
    }
    if (!bits.get(1)) {
      const run = bits.get(2) + 4;
      emit(bits.get(4), run);
    } else {
      const s = bits.get(2);
      if (s === 0) emit(0, 1);
      else if (s === 1) emit(0, 2);
      else if (s === 2) {
        const run = bits.get(4) + 9;
        emit(bits.get(4), run);
      } else {
        const run = bits.get(8) + 25;
        emit(bits.get(4), run);
      }
    }
  }
  return bits.aligned();
}

function read8bit(data: Uint8Array, pos: number, emit: Emit): number {
  const bits = new Bits(data, pos);
  while (!bits.done()) {
    const code = bits.get(8);
    if (code) {
      emit(code, 1);
    } else if (!bits.get(1)) {
      const run = bits.get(7);
      if (run === 0) break; // end of string
      emit(0, run);
    } else {
      const run = bits.get(7);
      emit(bits.get(8), run);
    }
  }
  return bits.aligned();
}
