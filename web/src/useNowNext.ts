import { api } from "./api";
import type { NowNext } from "./types";
import { useLazyBatch } from "./useLazyBatch";

const EMPTY: NowNext = { now: null, next: null };

const isStale = (nn: NowNext) => !!nn.now && nn.now.end <= new Date().toISOString();

// Loads now/next EPG only for channel rows that are visible; rows must carry data-channel-id.
export function useNowNext() {
  const { data, observe } = useLazyBatch(api.nowNext, EMPTY, { isStale });
  return { nowNext: data, observe };
}
