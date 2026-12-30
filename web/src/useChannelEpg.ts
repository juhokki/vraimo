import { useEffect, useRef, useState } from "react";
import { api } from "./api";
import type { Channel, EpgProgramme } from "./types";

const BATCH = 50;
const REFRESH_MS = 15 * 60_000;
const CHECK_MS = 60_000;
// Waits before asking again for guide data that failed to load; after these, every CHECK_MS.
const RETRY_MS = [5_000, 10_000, 20_000, 40_000];

/** Channels that have no guide data because loading it failed, and the last error. */
export interface EpgFailure {
  channels: ReadonlySet<number>;
  message: string;
}

// Full EPG for a whole channel list (a category or search results), requested as soon as the list
// arrives: batches of 50 in list order, so the top rows come first, and
// again after 15 minutes, or sooner after a failure (spec CH-14).
export function useChannelEpg(channels: Channel[]) {
  const [epg, setEpg] = useState<Record<number, EpgProgramme[]>>({});
  const [loading, setLoading] = useState(false);
  const [failure, setFailure] = useState<EpgFailure | null>(null);
  const loadedAt = useRef(new Map<number, number>());
  useEffect(() => {
    // Set when the list changes or the page goes, so batches still queued for the old list are dropped.
    let stale = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let retry = 0;
    const failed = new Set<number>();
    const ids = channels.map((c) => c.id);

    async function load(wanted: number[], first: boolean) {
      let ok = true;
      const cutoff = Date.now() - REFRESH_MS;
      const due = wanted.filter((id) => (loadedAt.current.get(id) ?? 0) <= cutoff);
      if (first) setLoading(due.length > 0);
      for (let i = 0; i < due.length; i += BATCH) {
        if (stale) return;
        const chunk = due.slice(i, i + BATCH);
        try {
          const result = await api.epgBatch(chunk);
          const now = Date.now();
          for (const id of chunk) loadedAt.current.set(id, now);
          setEpg((prev) => {
            const next = { ...prev };
            for (const id of chunk) next[id] = result[id] ?? [];
            return next;
          });
          if (stale) return;
          for (const id of chunk) failed.delete(id);
          setFailure((prev) => (prev && failed.size > 0 ? { ...prev, channels: new Set(failed) } : null));
        } catch (err) {
          if (stale) return;
          // Not marked as loaded: asked again soon. Channels with older data keep showing it.
          ok = false;
          for (const id of chunk) if (!loadedAt.current.has(id)) failed.add(id);
          if (failed.size > 0) {
            setFailure({ channels: new Set(failed), message: err instanceof Error ? err.message : String(err) });
          }
        }
        // The first batch covers the visible rows.
        if (first && i === 0 && !stale) setLoading(false);
      }
      if (stale) return;
      const wait = ok ? CHECK_MS : (RETRY_MS[retry] ?? CHECK_MS);
      retry = ok ? 0 : retry + 1;
      timer = setTimeout(() => void load(wanted, false), wait);
    }

    void load(ids, true);
    return () => {
      clearTimeout(timer);
      stale = true;
      setLoading(false);
      setFailure(null);
    };
  }, [channels]);

  return { epg, loading, failure };
}
