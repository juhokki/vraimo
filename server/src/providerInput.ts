import { once } from "node:events";
import type { Writable } from "node:stream";
import { RepeatFilter } from "./repeatFilter.js";

/**
 * Reads a live channel from the provider for ffmpeg (on its stdin), without the stretches the provider sends twice
 * (see repeatFilter.ts). It reconnects as ffmpeg's own HTTP input did (-reconnect, -reconnect_streamed,
 * -reconnect_on_network_error, -reconnect_delay_max 10, -rw_timeout 15 s): after the stream ends or a network error,
 * it tries again after 1, 2, 4 and 8 s, and gives up after that; an HTTP error from the provider ends it at once.
 * Giving up ends ffmpeg's input, and with it the session.
 */

const RETRY_DELAYS_MS = [1_000, 2_000, 4_000, 8_000];
/** No data for this long counts as a network error. */
const READ_TIMEOUT_MS = 15_000;
/** As ffmpeg's: some providers only serve known players. */
const USER_AGENT = "Lavf/62.12.102";

export class ProviderInput {
  private readonly abort = new AbortController();
  private stopped = false;
  /** Why the input gave up, or null. */
  error: string | null = null;

  /**
   * @param url The channel's stream at the provider (contains credentials: never log it).
   * @param label Names the stream in the log.
   */
  constructor(
    private readonly url: string,
    private readonly label: string,
  ) {}

  /** Starts reading into `out` (ffmpeg's stdin), ending it when the input gives up or is stopped. */
  pipeTo(out: Writable): void {
    out.on("error", () => this.stop());
    void this.run(out).finally(() => out.end());
  }

  stop(): void {
    this.stopped = true;
    this.abort.abort();
  }

  private async run(out: Writable): Promise<void> {
    const filter = new RepeatFilter(this.label);
    let attempt = 0;
    while (!this.stopped) {
      let received = false;
      try {
        const res = await fetch(this.url, { signal: this.abort.signal, headers: { "User-Agent": USER_AGENT } });
        if (!res.ok || !res.body) {
          this.error = `Server returned ${res.status} ${res.statusText}`.trim();
          await res.body?.cancel().catch(() => {});
          return;
        }
        const reader = res.body.getReader();
        try {
          while (!this.stopped) {
            const chunk = await readWithTimeout(reader);
            if (chunk === null) break;
            if (!received) {
              received = true;
              this.error = null;
              if (attempt > 0) console.log(`[live] ${this.label}: reconnected to the provider`);
              attempt = 0;
            }
            const data = filter.push(Buffer.from(chunk));
            if (data.length > 0 && !out.write(data)) await once(out, "drain", { signal: this.abort.signal });
          }
        } finally {
          reader.cancel().catch(() => {});
        }
        if (this.stopped) return;
        console.log(`[live] ${this.label}: the provider ended the stream; reconnecting`);
      } catch (err) {
        if (this.stopped) return;
        console.log(`[live] ${this.label}: provider connection failed (${describe(err)}); reconnecting`);
        this.error = describe(err);
      }
      if (attempt >= RETRY_DELAYS_MS.length) {
        this.error ??= "The provider stopped sending the stream";
        console.log(`[live] ${this.label}: giving up on the provider: ${this.error}`);
        return;
      }
      await sleep(RETRY_DELAYS_MS[attempt++], this.abort.signal);
    }
  }
}

/** The next chunk, null at the end; throws when nothing arrives for READ_TIMEOUT_MS. */
async function readWithTimeout(reader: ReadableStreamDefaultReader<Uint8Array>): Promise<Uint8Array | null> {
  let timer: NodeJS.Timeout | undefined;
  const timeout = new Promise<never>((_, reject) => {
    timer = setTimeout(() => reject(new Error(`no data for ${READ_TIMEOUT_MS / 1000} s`)), READ_TIMEOUT_MS);
  });
  try {
    const { done, value } = await Promise.race([reader.read(), timeout]);
    return done ? null : value;
  } finally {
    clearTimeout(timer);
  }
}

function describe(err: unknown): string {
  if (!(err instanceof Error)) return String(err);
  const cause = (err as { cause?: { code?: string; message?: string } }).cause;
  return cause?.code ?? cause?.message ?? err.message;
}

function sleep(ms: number, signal: AbortSignal): Promise<void> {
  return new Promise((resolve) => {
    const timer = setTimeout(resolve, ms);
    signal.addEventListener("abort", () => {
      clearTimeout(timer);
      resolve();
    }, { once: true });
  });
}
