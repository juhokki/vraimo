import { api } from "./api";
import type { EpgProgramme } from "./types";
import { useLazyBatch } from "./useLazyBatch";

const EMPTY: EpgProgramme[] = [];
const REFRESH_MS = 15 * 60_000;

const isStale = (_: EpgProgramme[], loadedAt: number) => Date.now() - loadedAt >= REFRESH_MS;

// Full EPG for visible grid rows inside a scroll container.
export function useChannelEpg(root: HTMLElement | null) {
  const { data, loading, observe } = useLazyBatch(api.epgBatch, EMPTY, {
    root,
    rootMargin: "300px 0px",
    refreshMs: 60_000,
    isStale,
  });
  return { epg: data, loading, observe };
}
