import { useEffect, useRef, useState } from "react";
import { api } from "./api";
import type { Channel, EpgProgramme } from "./types";

const BATCH = 50;
const REFRESH_MS = 15 * 60_000;
const CHECK_MS = 60_000;

// Full EPG for a whole channel list (a category or search results), requested as soon as the list
// arrives: batches of 50 in list order, so the top rows come first (spec CH-14).
export function useChannelEpg(channels: Channel[]) {
  const [epg, setEpg] = useState<Record<number, EpgProgramme[]>>({});
  const [loading, setLoading] = useState(false);
  const loadedAt = useRef(new Map<number, number>());
  // Bumped for every new list, so batches still queued for an old list are dropped.
  const generation = useRef(0);

  useEffect(() => {
    const gen = generation.current;
    const ids = channels.map((c) => c.id);

    async function load(wanted: number[], first: boolean) {
      const cutoff = Date.now() - REFRESH_MS;
      const due = wanted.filter((id) => (loadedAt.current.get(id) ?? 0) <= cutoff);
      if (first) setLoading(due.length > 0);
      for (let i = 0; i < due.length; i += BATCH) {
        if (generation.current !== gen) return;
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
        } catch {
          // Not marked as loaded: asked again on the next refresh check.
        }
        // The first batch covers the visible rows.
        if (first && i === 0 && generation.current === gen) setLoading(false);
      }
    }

    void load(ids, true);
    const timer = setInterval(() => void load(ids, false), CHECK_MS);
    return () => {
      clearInterval(timer);
      generation.current++;
      setLoading(false);
    };
  }, [channels]);

  return { epg, loading };
}
